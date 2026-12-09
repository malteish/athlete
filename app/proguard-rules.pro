# Keep rules beyond the consumer rules shipped by the libraries go here.
-dontwarn com.google.errorprone.annotations.**

# Polar BLE SDK (closed source). Its own consumer rules only cover protobuf. It is kept whole, because a
# class or member removed by R8 would only fail at runtime on the phone, during connecting or streaming,
# where no test of ours can see it. Costs some APK size; revisit once on-device tests pass with narrower rules.
-keep class com.polar.** { *; }
-keep class fi.polar.** { *; }
-keep class protocol.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
