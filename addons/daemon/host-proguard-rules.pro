# R8 rules for host-provided dependencies the daemon addon resolves at runtime.
# The app release build merges this file; addon-local keeps are in proguard-rules.pro.

# Shizuku is packaged by the host for its manifest provider. DaemonManager
# also calls it through Class.forName("rikka.shizuku.Shizuku").
-keep class rikka.shizuku.** { *; }
