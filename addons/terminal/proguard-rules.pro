# R8 rules for classes and dependencies packaged in the terminal addon APK.

# Termux classes are rewritten by the Gradle ASM instrumentation before R8 and
# read reflectively by TerminalSelectionBridge (fields/methods by name).
-keep class com.termux.** { *; }
