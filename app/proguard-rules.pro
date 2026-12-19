# Shrinking and optimizing, but no renaming: the app is open source, and a stack trace then reads as the code does.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# The full build's voice: Shizuku makes VoiceUserService by its name and constructor in its own process, and
# VoiceEngine's main runs from app_process (adb checks); the hidden audio setters are found by reflection.
-keep class ru.toxblh.otsvet.VoiceUserService { <init>(...); *; }
-keep class ru.toxblh.otsvet.IOtsvetVoice** { *; }
-keep class ru.toxblh.otsvet.VoiceEngine { public static void main(java.lang.String[]); }
