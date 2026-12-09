-keepattributes LineNumberTable,SourceFile
-keepnames class me.aap.** { *; }
-keep class me.app.fermatax.auto.** { *; }
-keep class org.videolan.libvlc.** { *; }
-keep class me.aap.fermata.vfs.sftp.** { *; }
-keep class me.aap.fermata.vfs.smb.** { *; }
-keep class androidx.car.app.** { *; }
-keep class io.github.muntashirakon.** { *; }
-keep class org.chromium.net.impl.NativeCronetEngineBuilderImpl { *; }

-dontwarn com.sun.jna.platform.win32.**
-dontwarn com.jcraft.jsch.PageantConnector
-dontwarn okio.*

-keepnames class androidx.media3.exoplayer.ExoPlayerImpl { *; }
-keepnames class androidx.media3.exoplayer.ExoPlayerImplInternal { *; }

# xFermaTube Projection: Settings calls the service by name (XfCarMode, the main code has no
# projection module), and the service loads its car UI by the name in the manifest.
-keepclassmembers class me.aap.fermata.projection.ProjectionService { public static <methods>; }
-keep class me.app.fermatax.auto.XfProjectionUi { <init>(); }
