# R8 rules for host classes the daemon addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# Called through Class.forName("rikka.shizuku.Shizuku") in DaemonManager.
-keep class rikka.shizuku.** { *; }

# Reached through android.system.Os.recvmsg/sendmsg for SCM_RIGHTS frames.
-keep class org.lsposed.hiddenapibypass.** { *; }

# The daemon speaks the host's UDS transport (compileOnly, never packaged).
-keep class io.furryr.file.uds.** { *; }
