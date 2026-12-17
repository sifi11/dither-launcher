# The terminal's JNI code looks these up by name.
-keep class com.termux.terminal.JNI { *; }
-keep class com.termux.terminal.** { native <methods>; }
# Crash reports should still name a file and a line.
-keepattributes SourceFile,LineNumberTable
