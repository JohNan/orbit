# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.johnan.orbit.**$$serializer { *; }
-keepclassmembers class com.johnan.orbit.** {
    *** Companion;
}
-keepclasseswithmembers class com.johnan.orbit.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class * { *; }
-keep class kotlinx.serialization.** { *; }

# Koin & Orbit components
-keep class org.koin.** { *; }
-keep class com.johnan.orbit.ui.AgyViewModel { *; }
-keep class com.johnan.orbit.state.TerminalViewModel { *; }
-keep class com.johnan.orbit.state.SettingsRepository { *; }
-keep class com.johnan.orbit.notification.** { *; }
-keep class com.johnan.orbit.network.** { *; }
-keep class com.johnan.orbit.security.** { *; }

# Terminal Emulator
-keep class com.johnan.terminal.** { *; }

# Ktor / OkHttp / Okio
-keep class io.ktor.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**

# Kotlin Coroutines
-keep class kotlinx.coroutines.** { *; }
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# ServiceLoader files
-keepdirectories META-INF/services

# Optional JVM / TLS / Logging dependencies
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
-dontwarn com.sun.jna.**
-dontwarn javax.annotation.**
-dontwarn sun.misc.**
