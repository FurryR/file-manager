# R8 rules for host classes the pulse addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# The listener is the host's UDS transport (compileOnly, never packaged).
-keep class io.furryr.file.uds.** { *; }

# JNI entry points and native->Kotlin callbacks addressed by name.
-keep class io.furryr.addon.pulse.PulseNative { *; }
-keepclassmembers class io.furryr.addon.pulse.PulseService {
    public void onSinkData(int);
    public void onSinkIdle();
    public void onMicState(boolean);
}
