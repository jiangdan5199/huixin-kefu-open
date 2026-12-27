# Room 实体与 DAO
-keep class com.huixin.outbound.data.db.entity.** { *; }
-keep class com.huixin.outbound.data.db.dao.** { *; }

# 百炼协议 DTO、数据库种子模型、同义词配置与笔记模型（Gson 反射字段不可混淆）
-keep class com.huixin.outbound.service.ai.dto.** { *; }
-keep class com.huixin.outbound.service.ai.RagSynonymExpander$Config { *; }
-keep class com.huixin.outbound.data.db.DemoDataModel { *; }
-keep class com.huixin.outbound.data.db.DemoDataModel$* { *; }
-keep class com.huixin.outbound.ui.crm.CustomerNote { *; }

# JNI 桥接类与方法
-keep class com.huixin.outbound.hardware.hfp.NativeHfpStackBridge { *; }
-keep class com.huixin.outbound.hardware.hfp.HfpNativeEvent { *; }

# OkHttp / Gson / Glide
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn com.google.gson.**
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# USB 串口库
-keep class com.hoho.android.usb.** { *; }
-dontwarn com.hoho.android.usb.**

# MPAndroidChart
-keep class com.github.mikephil.charting.** { *; }
