# OrcaView Android R8 / ProGuard Rules

# Keep JSch dynamic algorithm classes (loaded via Class.forName in JSch.config)
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
-dontwarn com.sun.jna.**

# Keep Android Foreground Service & Activity entry points
-keep class com.orcaview.android.MainActivity { *; }
-keep class com.orcaview.android.ssh.MonitorForegroundService { *; }

# Keep Kotlin coroutines metadata & GL renderer callbacks
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**
