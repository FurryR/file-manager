# Addon APKs compileOnly against this SDK and resolve it from the host at runtime.
# Host reachability alone cannot identify the classes and members they call.
-keep class io.furryr.file.addon.* { *; }
-keep class io.furryr.file.addon.api.** { *; }
-keep class io.furryr.file.core.** { *; }
-keep class io.furryr.file.home.HomeEntry { *; }
-keep class io.furryr.file.home.HomeEntryKind { *; }
-keep class io.furryr.file.provider.** { *; }
-keep class io.furryr.file.migrations.** { *; }
