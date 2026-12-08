# R8 keep rules for the release build.
#
# Addons compile against the host's shared libraries (they are compileOnly in
# every addon). R8 must not remove members the host itself never calls. Rules
# that exist for one addon live in addons/<id>/proguard-rules.pro and the
# release build merges them below.
-dontobfuscate

-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.compose.** { *; }
-keep class androidx.activity.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.core.** { *; }
-keep class androidx.collection.** { *; }
-keep class androidx.documentfile.** { *; }

# Host modules every addon links against.
-keep class io.furryr.file.core.** { *; }
-keep class io.furryr.file.apkformat.** { *; }

# protobuf-javalite reaches generated messages through runtime reflection, and
# addons call the lite runtime directly.
-keep class io.furryr.file.proto.** { *; }
-keep class com.google.protobuf.** { *; }

# JNI entry points and native->Kotlin callbacks addressed by name.
-keepclasseswithmembernames class * { native <methods>; }

# Manifest components are kept by the AAPT-generated rules; these two are also
# resolved through content:// authorities and exported URIs.
-keep class io.furryr.file.forward.ForwardFileProvider { *; }
-keep class io.furryr.file.picker.PickerDocumentsProvider { *; }
