# R8 rules for classes packaged in the wayland addon APK.

# JNI entry points addressed by name.
-keep class io.furryr.addon.wayland.NativeCompositor { *; }
