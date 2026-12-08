# R8 rules for host classes the terminal addon resolves at runtime.
# The host merges every addons/*/proguard-rules.pro into its release build;
# this module's own release build does not shrink.

# Termux classes are rewritten by the Gradle ASM instrumentation before R8 and
# read reflectively by TerminalSelectionBridge (fields/methods by name).
-keep class com.termux.** { *; }
