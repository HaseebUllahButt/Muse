# R8 rules for build.sh. R8 removes library code that Muse never calls. It does not rename or
# rewrite anything, so crash reports in Muse logs stay readable.
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class dev.player.** { *; }
# The native WebRTC code finds these classes and members by name.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
# Optional parts of OkHttp for other platforms.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.annotation.**
# Annotations that only matter to code checkers.
-dontwarn androidx.annotation.**
-dontwarn org.jetbrains.annotations.**
