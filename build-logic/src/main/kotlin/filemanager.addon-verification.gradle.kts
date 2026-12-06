import groovy.json.JsonSlurper
import java.util.zip.ZipFile

// Keep apksig on the convention plugin's classpath rather than adding a second
// dependency resolution mechanism to the root build script.
val verifyAddonPackaging = tasks.register("verifyAddonPackaging") {
    group = "verification"
    description = "Verifies signed addon APK integrity, payload structure and the staged addon index."
    dependsOn(":app:stageAddons")
    doLast {
        val addonModules = rootProject.subprojects.filter {
            it.plugins.hasPlugin("filemanager.addon-packaging")
        }
        addonModules.forEach { module ->
            val directory = module.layout.buildDirectory.dir("outputs/addon").get().asFile
            val apk = directory.resolve("addon.apk")
            requireVerifiedAddonApk(apk)
            if (directory.listFiles().orEmpty().map { it.name }.toSet() != setOf("addon.apk")) {
                throw GradleException("${module.path}: addon output must contain only addon.apk")
            }
            ZipFile(apk).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") == null) {
                    throw GradleException("${module.path}: APK has no AndroidManifest.xml")
                }
                if (zip.getEntry("classes.dex") == null && zip.getEntry("resources.arsc") == null) {
                    throw GradleException("${module.path}: APK carries no payload")
                }
            }
        }

        val staged = project(":app").layout.buildDirectory.dir("generated/addon-assets/addons").get().asFile
        val index = staged.resolve("index.json")
        if (!index.isFile) throw GradleException("Addon index.json was not staged")
        val entries = JsonSlurper().parse(index) as? List<*>
            ?: throw GradleException("Addon index.json must be an array of APK filenames")
        val expected = addonModules.filter { it.path.startsWith(":addons:") }
            .map { "io.furryr.addon.${it.name}.apk" }.toSet()
        if (entries.any { it !is String } || entries.size != expected.size || entries.toSet() != expected) {
            throw GradleException("Addon index.json must list each built-in addon exactly once: ${expected.sorted()}")
        }
        val stagedNames = staged.listFiles { file -> file.extension == "apk" }.orEmpty()
            .map { it.name }.toSet()
        if (stagedNames != expected) {
            throw GradleException("Staged addon APKs do not match index.json")
        }
        expected.forEach { name -> requireVerifiedAddonApk(staged.resolve(name)) }
    }
}

subprojects {
    val addonProject = this
    pluginManager.withPlugin("filemanager.addon-packaging") {
        verifyAddonPackaging.configure {
            dependsOn("${addonProject.path}:packageAddon")
        }
    }
}
