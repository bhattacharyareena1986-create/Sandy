# ==============================================================================
# SUPER MIXED MULTI MODEL — Release R8 / ProGuard Hardening Rules
# ==============================================================================

# Preserve generic signatures, annotations, inner/enclosing class metadata for reflection
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions,SourceFile,LineNumberTable
-keepparameternames

# Keep Crash Recovery Activity and Application entry point
-keep class com.example.SuperMixedApplication { *; }
-keep class com.example.crash.CrashRecoveryActivity { *; }
-keep class com.example.crash.CrashGuard { *; }

# Keep @Keep-annotated classes & members
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Room Database: Entities, DAOs, Database classes, and generated _Impl classes
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.example.database.** { *; }
-keep class **_Impl { *; }

# WebView @JavascriptInterface bridges (prevent method stripping or renaming)
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.example.ui.components.PreviewJsErrorBridge {
    @android.webkit.JavascriptInterface public <methods>;
}
-keepclassmembers class com.example.ui.components.PreviewErrorBridge {
    @android.webkit.JavascriptInterface public <methods>;
}
-keepclassmembers class com.example.audit.** {
    @android.webkit.JavascriptInterface public <methods>;
}

# Firebase Firestore DTOs, Auth, App Check & AI Logic
-keepclassmembers class * {
    @com.google.firebase.firestore.DocumentId <fields>;
    @com.google.firebase.firestore.ServerTimestamp <fields>;
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.IgnoreExtraProperties <fields>;
}
-keep class com.google.firebase.** { *; }
-keep class com.google.firebase.auth.** { *; }
-keep class androidx.credentials.** { *; }
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
-keepnames class androidx.credentials.exceptions.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keepnames class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.example.security.** { *; }
-keep class com.example.providers.SmartGatewayAdapter { *; }
-keep class com.example.providers.SmartGatewayAdapter$* { *; }
-keep class com.example.providers.GatewayAuthCredential { *; }
-keep class com.example.providers.GatewayStageResult { *; }
-keep class com.example.providers.GatewayLiveProbeResult { *; }
-keep class com.example.providers.GatewayVerificationResult { *; }
-keep class com.example.providers.GatewayTelemetryHeaders { *; }
-keep class com.example.providers.GatewayHealthResult { *; }
-keep class com.example.providers.ProviderTelemetrySnapshot { *; }
-keep class com.example.providers.ProviderCompletionResult { *; }
-keep class com.example.providers.ProviderRequest { *; }
-keep class com.example.repositories.WorkspaceBackupSummary { *; }
-keep class com.example.repositories.ParsedWorkspaceBackup { *; }
-dontwarn com.google.firebase.**
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Moshi / JSON DTOs & Adapters
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
    @com.squareup.moshi.FromJson <methods>;
    @com.squareup.moshi.ToJson <methods>;
}
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class com.squareup.moshi.** { *; }
-keep class com.example.models.** { *; }
-keep class com.example.data.models.** { *; }
-keep class com.example.network.** { *; }
-keep class com.example.fusion.** { *; }
-keep class com.example.multimodal.** { *; }
-dontwarn com.squareup.moshi.**

# Kotlinx Serialization / Gson safety (if transitively included)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-dontwarn com.google.gson.**

# OkHttp3 & Retrofit2
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepattributes Signature
-keepclassmembers class retrofit2.** { *; }
-keepclasseswithmembers interface * {
    @retrofit2.http.* <methods>;
}

# Kotlin Coroutines & WorkManager
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keep class * extends androidx.work.CoroutineWorker { *; }
-keep class * extends androidx.work.Worker { *; }
-keep class com.example.quota.QuotaRecoveryWorker { *; }
-keep class com.example.media.** { *; }

# Media3 / ExoPlayer / Transformer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Coil Image Loading
-keep class coil.** { *; }
-dontwarn coil.**

# Sandy Studio Core & LiteRT 1.4.0
-keep class com.sandyos.studio.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litert.**
-dontwarn org.tensorflow.**
