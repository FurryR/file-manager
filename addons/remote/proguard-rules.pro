# R8 rules for host classes the remote addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# JSch resolves cipher/kex/signature implementations from string names.
-keep class com.jcraft.jsch.** { *; }

# commons-net instantiates FTP config/parser classes from string names.
-keep class org.apache.commons.net.** { *; }

# Optional backends referenced by kept libraries but never shipped: JSch's
# BouncyCastle/JNA/GSS/slf4j/AF_UNIX paths and Android's removed
# sun.security.x509 shim.
-dontwarn com.sun.jna.**
-dontwarn org.bouncycastle.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
-dontwarn sun.security.x509.**
