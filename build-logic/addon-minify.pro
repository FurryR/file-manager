# R8 configuration shared by every builtin addon APK.
#
# Addons compile against host classes (compileOnly), so R8 sees those classes
# as missing and must not fail on them. Obfuscation is on: the entry classes,
# published API packages and JNI bridges are pinned by the keeps below.
-dontwarn **

# Shared layers bundled by more than one addon and handed across an addon
# boundary (agent-api events, daemon/hub transport). Renaming each copy
# independently would give the same wire type two identities.
-keep class io.furryr.file.proto.** { *; }
-keep class io.furryr.file.uds.** { *; }

# Entry points instantiated by name from the package descriptor and called by
# the host through the contract interfaces. The contract is compileOnly, so R8
# cannot resolve `implements` against it and those two rules match nothing;
# keep the entry classes, the service classes the descriptor starts by name and
# the API packages another addon links against. Everything else in the addon is
# still shrunk and renamed.
-keep class io.furryr.addon.**.*Addon { *; }
-keep class io.furryr.addon.**.api.** { *; }
-keep class io.furryr.addon.pulse.PulseService { *; }
-keep class io.furryr.addon.wayland.WaylandService { *; }
-keep class io.furryr.addon.browser.http.WebTransferService { *; }
# The agent publishes its API from the implementation package.
-keep class io.furryr.file.agent.** { *; }
-keep class * implements io.furryr.file.addon.api.Addon { *; }
-keep class * implements io.furryr.file.addon.api.AddonService { *; }
-keep class * implements java.nio.charset.spi.CharsetProvider { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Stacks that build instances from string names or annotations.
-keep class com.google.protobuf.** { *; }
-keep class com.jcraft.jsch.** { *; }
# `DefaultFTPFileEntryParserFactory` instantiates parsers by class name.
-keep class org.apache.commons.net.ftp.parser.** { *; }
