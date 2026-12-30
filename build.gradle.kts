plugins {
    id("com.android.application") version "8.6.1" apply false
    id("com.android.library") version "8.6.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21" apply false
    id("com.google.protobuf") version "0.9.4" apply false
    id("filemanager.addon-verification")
}

// ── Module graph guard ───────────────────────────────────────────────
// Gradle already rejects real project cycles: a cycle is unbuildable. What it
// does not reject is an edge in the wrong direction (a lower layer reaching
// up) or an implicit one hidden behind a transitive `api`. This map pins every
// allowed edge, and `verifyModuleDependencies` fails `check` on:
//   - a declared project dependency outside the map,
//   - an `import io.furryr.file.<module>.*` outside the map, which catches
//     imports that only compile through a transitive `api` leak.
// Add an edge here when a new cross-module dependency is genuinely intended.
val moduleDependencies: Map<String, Set<String>> = mapOf(
    ":uds" to emptySet(),
    ":core" to emptySet(),
    ":proto" to emptySet(),
    ":apk-format" to emptySet(),
    ":addon-api" to setOf(":core"),
    // The runtime holds the registration surface, and `world` callbacks receive
    // the live FileWorld, so it sees :core types through :addon-api's api edge.
    ":addon-runtime" to setOf(":apk-format", ":core", ":addon-api"),
    ":addon-fixtures" to emptySet(),
    ":addon-fixtures:producer" to setOf(":addon-api"),
    ":addon-fixtures:consumer" to setOf(":addon-api"),
    ":addons" to emptySet(),
    ":addons:daemon-api" to setOf(":core", ":addon-api"),
    ":addons:remote-api" to setOf(":core"),
    ":addons:ftp-api" to setOf(":core"),
    ":addons:hub-api" to setOf(":core"),
    ":addons:utility-api" to setOf(":addon-api"),
    ":addons:folder-api" to setOf(":addon-api"),
    ":addons:browser-api" to setOf(":addon-api"),
    ":addons:pulse-api" to setOf(":addon-api"),
    ":addons:wayland-api" to setOf(":addon-api"),
    ":addons:container-api" to setOf(":addon-api", ":addons:daemon-api"),
    ":addons:archive" to setOf(":core", ":addon-api"),
    ":addons:image" to setOf(":core", ":addon-api"),
    ":addons:container" to setOf(":core", ":addon-api", ":addons:container-api", ":addons:daemon-api", ":addons:agent-api", ":addons:pulse-api", ":addons:wayland-api"),
    ":addons:daemon" to setOf(":core", ":addon-api", ":addons:daemon-api", ":addons:utility-api", ":proto", ":uds"),
    ":addons:local" to setOf(":core", ":addon-api", ":addons:daemon-api"),
    ":addons:ftp-server" to setOf(":core", ":addon-api", ":addons:ftp-api"),
    ":addons:remote" to setOf(":core", ":addon-api", ":addons:remote-api"),
    ":addons:hub" to setOf(":core", ":addon-api", ":addons:hub-api", ":addons:daemon-api", ":addons:agent-api", ":proto", ":uds"),
    ":addons:pulse" to setOf(":core", ":addon-api", ":addons:pulse-api", ":uds"),
    ":addons:saf" to setOf(":core", ":addon-api"),
    ":addons:utility" to setOf(":core", ":addon-api", ":addons:utility-api", ":addons:folder-api", ":addons:browser-api"),
    ":addons:wayland" to setOf(":core", ":addon-api", ":addons:wayland-api"),
    ":addons:agent-api" to setOf(":core", ":addon-api", ":proto", ":addons:daemon-api"),
    ":addons:apk-api" to setOf(":addon-api"),
    ":addons:folder" to setOf(":core", ":addon-api", ":addons:remote-api", ":addons:folder-api"),
    ":addons:browser" to setOf(":core", ":addon-api", ":addons:browser-api"),
    ":addons:apk" to setOf(":apk-format", ":core", ":addon-api", ":addons:apk-api"),
    ":addons:editor" to setOf(":core", ":addon-api", ":addons:daemon-api"),
    ":addons:terminal" to setOf(":core", ":addon-api", ":addons:container-api"),
    ":addons:agent" to setOf(":core", ":addon-api", ":addons:agent-api", ":addons:daemon-api", ":proto"),
    ":app" to setOf(
        ":core", ":addon-api", ":apk-format", ":addon-runtime",
    ),
)
val packageOwners: Map<String, Set<String>> = buildMap {
    listOf("uds", "core", "proto")
        .forEach { put("io.furryr.file.$it", setOf(":$it")) }
    put("io.furryr.file.migrations", setOf(":addon-api"))
    put("io.furryr.file.apkformat", setOf(":apk-format"))
    put("io.furryr.file.addon.runtime", setOf(":addon-runtime"))
    // Registration contract for plugin entries.
    put("io.furryr.file.addon", setOf(":addon-api"))
    // Renderer/page/tab/home skeleton is shell-owned; the API contract types
    // (exceptions, location records) live in :addon-api.
    put("io.furryr.file.addon.api", setOf(
        ":app", ":addon-api", ":addon-runtime", ":addon-fixtures:producer", ":addon-fixtures:consumer",
        ":addons:archive", ":addons:container", ":addons:daemon", ":addons:ftp-server", ":addons:hub",
        ":addons:local", ":addons:pulse", ":addons:remote", ":addons:saf", ":addons:utility", ":addons:wayland",
        ":addons:agent", ":addons:agent-api", ":addons:apk", ":addons:apk-api",
        ":addons:browser", ":addons:editor",
        ":addons:folder", ":addons:terminal", ":addons:daemon-api", ":addons:remote-api",
    ))
    put("io.furryr.file.addon.api.execution", setOf(":addon-api"))
    put("io.furryr.file.addon.api.source", setOf(":addon-api"))
    // Location records a plugin imports from the host (SAF today).
    put("io.furryr.file.addon.api.location", setOf(":addon-api"))
    put("io.furryr.file.provider", setOf(":app", ":addon-api", ":addons:remote", ":addons:browser"))
    put("io.furryr.file.provider.model", setOf(":app", ":addon-api", ":addons:remote", ":addons:browser"))
    put("io.furryr.addon.daemon.api", setOf(":addons:daemon-api"))
    put("io.furryr.addon.remote.api", setOf(":addons:remote-api"))
    put("io.furryr.addon.ftp.api", setOf(":addons:ftp-api"))
    put("io.furryr.addon.hub.api", setOf(":addons:hub-api"))
    put("io.furryr.addon.utility.api", setOf(":addons:utility-api"))
    put("io.furryr.addon.folder.api", setOf(":addons:folder", ":addons:folder-api"))
    put("io.furryr.addon.browser.api", setOf(":addons:browser-api", ":addons:browser"))
    put("io.furryr.addon.pulse.api", setOf(":addons:pulse-api"))
    put("io.furryr.addon.wayland.api", setOf(":addons:wayland-api"))
    put("io.furryr.addon.container.api", setOf(":addons:container-api"))
    put("io.furryr.file.container", setOf(":addons:container"))
    put("io.furryr.addon.pulse", setOf(":addons:pulse"))
    put("io.furryr.addon.saf", setOf(":addons:saf"))
    put("io.furryr.addon.utility", setOf(":addons:utility"))
    put("io.furryr.addon.wayland", setOf(":addons:wayland"))
    put("io.furryr.addon.fixture.producer", setOf(":addon-fixtures:producer"))
    put("io.furryr.addon.fixture.consumer", setOf(":addon-fixtures:consumer"))
    put("io.furryr.addon.daemon", setOf(":addons:daemon"))
    put("io.furryr.addon.local", setOf(":addons:local"))
    put("io.furryr.addon.archive", setOf(":addons:archive"))
    put("io.furryr.addon.image", setOf(":addons:image"))
    put("io.furryr.addon.container", setOf(":addons:container"))
    put("io.furryr.addon.ftp", setOf(":addons:ftp-server"))
    put("io.furryr.addon.remote", setOf(":addons:remote"))
    put("io.furryr.addon.hub", setOf(":addons:hub"))
    // Termux classes live only inside the terminal plugin now.
    put("com.termux.view", setOf(":addons:terminal"))
    put("com.termux.terminal", setOf(":addons:terminal"))
    // The agent addon owns settings, session files and UI; :app keeps only the
    // container-root seam through AgentEnvironment, and :addons:agent-api owns
    // the contract shared with :addons:hub.
    put("io.furryr.file.agent", setOf(":addons:agent-api", ":app", ":addons:agent", ":addons:hub"))
    // The shell owns the terminal sheet and drawer; the terminal plugin only
    // ships the Termux surface, PTY sessions and the extra-key row.
    put("io.furryr.file.terminal", setOf(":addons:terminal", ":app"))
    put("io.furryr.addon.terminal", setOf(":addons:terminal"))
    put("io.furryr.file.devtools", setOf(":addons:browser"))
    put("io.furryr.addon.agent", setOf(":addons:agent"))
    put("io.furryr.addon.apk.api", setOf(":addons:apk-api", ":app", ":addons:apk"))
    put("io.furryr.addon.apk", setOf(":addons:apk"))
    put("io.furryr.addon.browser", setOf(":addons:browser"))
    put("io.furryr.addon.editor", setOf(":addons:editor"))
    put("io.furryr.file.adblock", setOf(":addons:browser"))
    put("io.furryr.file.userscript", setOf(":addons:browser"))
    put("io.furryr.file.render", setOf(":app", ":addons:browser", ":addons:editor"))
    put("io.furryr.addon.folder", setOf(":addons:folder"))
    put("io.furryr.file.home", setOf(":app", ":addon-api"))
    listOf(
        "", "cache", "clipboard", "crash", "forward",
        "model", "open", "picker", "settings", "shell",
        "store", "store.migrations", "ui.components", "ui.icons", "ui.screens",
        "ui.shell", "ui.state", "ui.theme", "ui.util", "util",
    ).forEach { suffix -> put("io.furryr.file" + if (suffix.isEmpty()) "" else ".$suffix", setOf(":app")) }
    // The editor addon owns the text editor, its grammars and the LSP engine.
    put("io.furryr.file.editor", setOf(":addons:editor"))
    put("io.furryr.file.lsp", setOf(":addons:editor"))
}

val verifyNoUiInCore = tasks.register("verifyNoUiInCore") {
    group = "verification"
    description = "Fails when a non-UI module imports Compose or app localization."
    val uiFree = setOf(":core", ":uds", ":proto", ":addon-runtime")
    val forbidden = listOf(
        Regex("^import androidx\\.compose\\."),
        Regex("^import androidx\\.activity\\.compose\\."),
        Regex("^import io\\.furryr\\.file\\.R(\\.|$)"),
        Regex("\\bstringResource\\s*\\("),
        Regex("\\bgetString\\s*\\(\\s*R\\."),
    )
    doLast {
        val violations = mutableListOf<String>()
        subprojects.filter { it.path in uiFree }.forEach { module ->
            module.projectDir.resolve("src").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    file.useLines { lines ->
                        lines.forEachIndexed { index, line ->
                            if (forbidden.any { it.containsMatchIn(line) }) {
                                violations += "${module.path}:${file.relativeTo(module.projectDir)}:${index + 1}: $line"
                            }
                        }
                    }
                }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "UI leak in a non-UI module:\n" +
                    violations.joinToString("\n") { "  - $it" },
            )
        }
    }
}

val verifyModuleDependencies = tasks.register("verifyModuleDependencies") {
    group = "verification"
    description = "Fails when a module declares or imports a dependency outside the allowed module graph."
    doLast {
        val violations = mutableListOf<String>()
        val declarationOwners = mutableMapOf<String, String>()
        val sources = subprojects.associateWith { module ->
            module.projectDir.resolve("src").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }.toList()
        }
        sources.forEach { (module, files) ->
            files.forEach { file ->
                val text = file.readText()
                val pkg = Regex("(?m)^package ([A-Za-z0-9_.]+)").find(text)?.groupValues?.get(1)
                    ?: return@forEach
                val owners = packageOwners[pkg] ?: packageOwners.entries
                    .filter { (prefix, _) -> prefix != "io.furryr.file" && pkg.startsWith("$prefix.") }
                    .maxByOrNull { it.key.length }?.value
                if (owners == null || module.path !in owners) {
                    violations += "${module.path}: unclaimed package $pkg in ${file.relativeTo(module.projectDir)}"
                }
                Regex("(?m)^(?:(?:public|internal|private|sealed|data|enum|annotation|abstract|open|value|fun|expect|actual|const|override|operator|inline|suspend) +)*(?:class|interface|object|typealias|fun|val|var) +([A-Za-z_][A-Za-z0-9_]*)")
                    .findAll(text).forEach { match ->
                        declarationOwners["$pkg.${match.groupValues[1]}"] = module.path
                    }
            }
        }
        subprojects.forEach { module ->
            val name = module.path
            val allowed = moduleDependencies[name]
            if (allowed == null) {
                violations += "$name: module is not listed in moduleDependencies"
                return@forEach
            }
            module.configurations
                .filter { it.name.matches(Regex("^(api|implementation|compileOnly|runtimeOnly).*")) }
                .forEach { configuration ->
                    configuration.dependencies
                        .filterIsInstance<org.gradle.api.artifacts.ProjectDependency>()
                        .forEach { dependency ->
                            val target = dependency.dependencyProject.path
                            if (target != name && target !in allowed) {
                                violations += "$name: declares $target in ${configuration.name}"
                            }
                        }
                }
            sources.getValue(module).asSequence()
                .forEach { file ->
                    file.useLines { lines ->
                        lines.filter { it.startsWith("import io.furryr.file.") || it.startsWith("import io.furryr.addon.") }
                            .forEach { line ->
                                val imported = line.removePrefix("import ").trim().substringBefore(" as ")
                                val target = declarationOwners.entries
                                    .filter { (symbol, _) -> imported == symbol || imported.startsWith("$symbol.") }
                                    .maxByOrNull { it.key.length }?.value
                                    ?: packageOwners.entries
                                        .filter { (pkg, owners) ->
                                            owners.size == 1 &&
                                                (imported == "$pkg.*" || imported.substringBeforeLast('.') == pkg ||
                                                    (pkg != "io.furryr.file" && imported.startsWith("$pkg.")))
                                        }
                                        .maxByOrNull { it.key.length }?.value?.single()
                                if (target == null) {
                                    violations += "$name: imports unclaimed symbol $imported in ${file.relativeTo(module.projectDir)}"
                                } else if (target != name && target !in allowed) {
                                    violations += "$name: imports $target in " +
                                        file.relativeTo(module.projectDir)
                                }
                            }
                    }
                }
        }
        // An API module is the contract side of one addon. It may depend on
        // neutral layers and on other API modules, never on a concrete addon
        // implementation: the implementation must be able to change or
        // disappear without the contract changing.
        val apiModules = subprojects.map { it.path }
            .filter { it == ":addon-api" || it.endsWith("-api") }.toSet()
        val apiAllowed = apiModules + setOf(":core", ":proto", ":uds", ":apk-format")
        subprojects.filter { it.path in apiModules }.forEach { module ->
            module.configurations
                .filter { it.name.matches(Regex("^(api|implementation|compileOnly|runtimeOnly).*")) }
                .forEach { configuration ->
                    configuration.dependencies
                        .filterIsInstance<org.gradle.api.artifacts.ProjectDependency>()
                        .forEach { dependency ->
                            val target = dependency.dependencyProject.path
                            if (target != module.path && target !in apiAllowed) {
                                violations += "${module.path}: API module depends on concrete $target in ${configuration.name}"
                            }
                        }
                }
        }
        // The shell consumes only host-owned contracts. Addon implementation
        // and API modules may import the host, never the other way around.
        moduleDependencies.getValue(":app")
            .filter { it.startsWith(":addons:") }
            .forEach { violations += ":app: depends on addon module $it" }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Module dependency graph violated (see moduleDependencies in build.gradle.kts):\n" +
                    violations.distinct().sorted().joinToString("\n") { "  - $it" },
            )
        }
    }
}


subprojects {
    pluginManager.withPlugin("com.android.library") {
        dependencies.constraints.add("implementation", "org.jetbrains:annotations:23.0.0") {
            // compileOnly(:core) brings coroutines' annotations to compile, not runtime.
            // AGP aligns compile to runtime, so stdlib's 13.0 must not pin it lower.
            because("Keep annotations compatible with compile-only coroutines on both classpaths")
        }
    }

    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(rootProject.tasks.named("verifyModuleDependencies"), rootProject.tasks.named("verifyNoUiInCore"))
    }
}

