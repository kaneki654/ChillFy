# R8 rules for the release build.

# yt-dlp runs through youtubedl-android, which reads JSON with Jackson (by reflection) and unpacks
# Python and ffmpeg with Apache Commons: keep the whole stack exactly as shipped.
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class org.apache.commons.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
-dontwarn com.fasterxml.jackson.**
-dontwarn org.apache.commons.**
-dontwarn java.beans.**
