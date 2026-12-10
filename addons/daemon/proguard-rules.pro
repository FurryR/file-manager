# R8 rules for classes packaged in the daemon addon APK.
# Host-provided dependencies are kept separately in host-proguard-rules.pro.

# HiddenApiBypass ships with the addon's UDS transport for SCM_RIGHTS frames.
-keep class org.lsposed.hiddenapibypass.** { *; }

# The daemon packages its own UDS transport; it is not supplied by the host.
-keep class io.furryr.file.uds.** { *; }
