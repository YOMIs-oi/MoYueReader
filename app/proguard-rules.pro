# Keep all MoYue data models, WebView JS interfaces, and ViewBinding classes
-keep class com.moyue.reader.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Gson serialization safety
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses
-keep class com.google.gson.** { *; }

# PDFBox-Android & BouncyCastle
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.bouncycastle.**

# Junrar & Jsoup
-keep class com.github.junrar.** { *; }
-dontwarn com.github.junrar.**
-dontwarn org.jsoup.**
-dontwarn javax.xml.**
-dontwarn java.awt.**
-dontwarn org.slf4j.**
