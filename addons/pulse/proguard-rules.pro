# R8 rules for classes packaged in the pulse addon APK.

# The listener's UDS transport is packaged in this addon, not the host.
-keep class io.furryr.file.uds.** { *; }

# JNI entry points and native->Kotlin callbacks addressed by name.
-keep class io.furryr.addon.pulse.PulseNative { *; }
-keepclassmembers class io.furryr.addon.pulse.PulseService {
    public void onSinkData(int);
    public void onSinkIdle();
    public void onMicState(boolean);
}
