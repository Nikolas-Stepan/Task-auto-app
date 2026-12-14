# C++ exports use the full JVM method names. Keep the two small bridge classes stable.
-keep class app.spillway.core.inference.jni.**Native { *; }

# The Anthropic SDK uses Jackson's reflective data binding.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class com.anthropic.models.** { *; }
-keep class com.anthropic.core.** { *; }
# Only the SDK's Java class-to-schema generator uses these JDK reflection APIs.
# Our adapter supplies JSON tool schemas directly, including on Android.
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn java.lang.reflect.AnnotatedType
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.* <fields>;
    @com.fasterxml.jackson.annotation.* <methods>;
}

# Room and WorkManager persist names across app updates.
-keepnames class * extends androidx.work.ListenableWorker
-keepnames class * extends androidx.room.RoomDatabase
