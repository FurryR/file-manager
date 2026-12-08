# R8 rules for host classes the hub addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# The hub serves the host's UDS transport (compileOnly, never packaged).
-keep class io.furryr.file.uds.** { *; }
