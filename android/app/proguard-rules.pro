# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class com.binancemanager.futures.**$$serializer { *; }
-keepclassmembers class com.binancemanager.futures.** {
    *** Companion;
}
-keepclasseswithmembers class com.binancemanager.futures.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
