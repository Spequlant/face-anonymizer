# MediaPipe Tasks (JNI + reflexe modelového balíčku)
-keep class com.google.mediapipe.** { *; }
-keepclassmembers class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Protobuf / flatbuffers, které Tasks tahají tranzitivně
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**
-keep class com.google.flatbuffers.** { *; }
-dontwarn com.google.flatbuffers.**

-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes *Annotation*

# Od 1.8 (debugMinified): Flogger (závislost MediaPipe) hledá backend přes Class.forName – bez keep by ho R8 odstranil.
-keep class com.google.common.flogger.** { *; }
-dontwarn com.google.common.flogger.**

# Protobuf lite: pole zpráv se čtou reflexí (GeneratedMessageLite) – pojistka navíc k -keep com.google.protobuf.**
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# Výčty aplikace se ukládají jménem (SettingsCodec / extras služby: valueOf).
-keepclassmembers enum com.example.faceanonymizer.** { *; }
