# Add project specific ProGuard rules here.

# Keep app classes
-keep class com.infrared.manager.MainActivity { *; }
-keep class com.infrared.manager.IrMqttService { *; }

# Keep JSON
-keep class org.json.** { *; }

# Paho MQTT client
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-dontwarn org.eclipse.paho.client.mqttv3.**

# AndroidX
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
