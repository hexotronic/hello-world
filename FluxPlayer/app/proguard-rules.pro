# FFmpeg-Erweiterung (JNI)
-keep class io.github.anilbeesetti.nextlib.** { *; }
-keep class androidx.media3.decoder.** { *; }
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# NAS: smbj (SMB2/3) + mbassador-Ereignisbus (findet Empfänger per Reflexion über @Handler)
-keep class com.hierynomus.** { *; }
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class * { @net.engio.mbassy.listener.Handler *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.hexotronic.fluxplayer.nas.** { *; }
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn com.sun.security.**
-dontwarn sun.security.**

# VLC-Engine (JNI ruft Java-Klassen/Felder per Name auf)
-keep class org.videolan.libvlc.** { *; }
-keep class org.videolan.medialibrary.** { *; }
-dontwarn org.videolan.**
