# R8 keep rules for the release build.
#
# Addons compile against the host's shared libraries (compileOnly). R8 must
# not remove members the host itself never calls. Addon-specific keeps for
# host-provided dependencies live in addons/<id>/host-proguard-rules.pro;
# the release build merges only those files, never addon-local shrinker rules.
-dontobfuscate

-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.compose.** { *; }
-keep class androidx.activity.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.core.** { *; }
-keep class androidx.collection.** { *; }

# Host modules every addon links against.
-keep class io.furryr.file.core.** { *; }
-keep class io.furryr.file.apkformat.** { *; }

# JNI entry points and native->Kotlin callbacks addressed by name.
-keepclasseswithmembernames class * { native <methods>; }

# Manifest components are kept by the AAPT-generated rules; these two are also
# resolved through content:// authorities and exported URIs.
-keep class io.furryr.file.forward.ForwardFileProvider { *; }
-keep class io.furryr.file.picker.PickerDocumentsProvider { *; }
