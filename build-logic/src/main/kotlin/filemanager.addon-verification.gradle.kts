import groovy.json.JsonSlurper
import java.security.MessageDigest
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
            ?: throw GradleException("Addon index.json must be an array of package digests")
        val expected = addonModules.filter { it.path.startsWith(":addons:") }
            .map { module ->
                val android = module.extensions.getByType<com.android.build.api.dsl.ApplicationExtension>()
                "${requireNotNull(android.defaultConfig.applicationId)}.apk"
            }.toSet()
        val indexed = entries.map { entry ->
            val row = entry as? Map<*, *> ?: throw GradleException("Invalid addon index entry")
            val name = "${row["id"]}.apk"
            val apk = staged.resolve(name)
            if (name !in expected || !apk.isFile) throw GradleException("Unknown staged addon $name")
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (row["sha256"] != actual) throw GradleException("Addon index digest does not match $name")
            name
        }
        if (indexed.size != expected.size || indexed.toSet() != expected) {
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
