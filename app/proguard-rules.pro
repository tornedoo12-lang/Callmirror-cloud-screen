# Add project specific ProGuard / R8 rules here.
# Keep JSON model fields and OkHttp annotations if minify is enabled later.
-keepattributes *Annotation*
-keepclassmembers class com.example.callmirror.CallPayload { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
