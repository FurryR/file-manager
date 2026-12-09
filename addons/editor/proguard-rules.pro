# R8 rules for host classes the editor addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# R8 8.6 miscompiles joni's enum-unboxed REDUCE_TABLE. All static fields are
# removed and QuantifierNode.<clinit> becomes `throw null`, so the first regex
# built by the TextMate tokenizer kills the editor thread with
# ExceptionInInitializerError; reduceNestedQuantifier is corrupted the same
# way. Keep the engine's enums so R8 cannot unbox them.
-keep enum org.joni.** { *; }
-keep enum org.jcodings.** { *; }

# TextMate grammars/themes are read from assets; tm4e clones configuration
# objects through Class.getMethod("clone"), so no-arg clone methods have to
# survive shrinking even though no direct call site exists.
-keep class org.eclipse.tm4e.core.internal.utils.ObjectCloner { *; }
-keepclassmembers class org.eclipse.tm4e.** {
    public *** clone();
}

# tm4e deserializes language-configuration JSON through Gson. The model has no
# direct instantiation site, so R8 optimization makes LanguageConfiguration
# abstract and drops its no-arg constructor; Gson then fails with "Abstract
# classes can't be instantiated". Keep the whole model package (a handful of
# tiny classes) as a reflective entry point.
-keep class org.eclipse.tm4e.languageconfiguration.internal.model.** { *; }

# Same Gson pattern in sora's grammar list reader: the model has no direct
# instantiation site and only a non-default constructor, so Gson currently
# falls back to Unsafe allocation. Keep it from being abstractified too.
-keep class io.github.rosemoe.sora.langs.textmate.registry.reader.LanguageDefinitionReader$LanguageDefinitionList { *; }

# sora-editor calls androidx.collection's synthetic MutableIntList constructor
# directly; the host's rule does not travel with this addon's own APK.
-keep class androidx.collection.** { *; }

# Optional backends of the kept tokenizer libraries.
-dontwarn org.apache.logging.log4j.**
-dontwarn org.eclipse.jdt.annotation.**
