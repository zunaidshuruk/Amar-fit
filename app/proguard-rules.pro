# KardIQ release ProGuard / R8 rules

# Preserve line numbers and mask file names for readable Play Console crash traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Keep Firestore-mapped data classes and their fields (used with DocumentSnapshot.toObject)
-keepclassmembers class com.example.data.local.** {
    public <init>(...);
    <fields>;
}
-keep class com.example.data.local.** { *; }
-keep class com.example.data.model.** { *; }
-keep class com.example.data.subscription.** { *; }
-keep class com.example.data.repository.FirebaseManager$FriendStatsInfo { *; }
-keep class com.example.data.remote.** { *; }

# NotificationPrefsCodec reads these through Moshi's reflective Kotlin adapter: names and Kotlin metadata must survive R8
-keep class com.example.data.notifications.** { *; }
-keep class kotlin.Metadata { *; }

# Moshi & Kotlin codegen adapters
-keepclasseswithmembers class * {
    @com.squareup.moshi.* <fields>;
}
-keep class com.squareup.moshi.** { *; }
-keep class **JsonAdapter {
    public <init>(com.squareup.moshi.Moshi);
}

# Retrofit & OkHttp
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn javax.annotation.**

# Room database & generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Firebase & Google Play Services / Billing / Ads / Health Connect
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**
-dontwarn com.android.billingclient.**
-keep class com.android.billingclient.api.** { *; }
-keep class androidx.health.connect.client.** { *; }

# LiteRT-LM / ML Kit / ZXing
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.mlkit.**
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.mlkit.** { *; }
