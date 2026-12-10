# R8 rules for classes packaged in the hub addon APK.

# The hub packages its own UDS transport; it is not supplied by the host.
-keep class io.furryr.file.uds.** { *; }
