# R8 rules for host classes the wayland addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# JNI entry points addressed by name.
-keep class io.furryr.addon.wayland.NativeCompositor { *; }
