# GoHiking Release 混淆规则（DEV §7.1）
# ✅ 高德 jar 内没有任何 proguard/consumer 规则（T-17 实测），全部手写。

# ---------- 高德 SDK ----------
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.loc.** { *; }
-dontwarn com.amap.api.**
-dontwarn com.autonavi.**

# 保留反射/序列化用到的注解与内部类（keepattributes 全仓只声明一次）
# ⚠ 审查修复：补 `SourceFile,LineNumberTable` —— 原规则只保了 Annotation/InnerClasses/Signature
#   ⇒ release 包的崩溃栈**没有行号**，而 `GhDiagnostics` 正是靠这个栈做线上定位
#   ⇒ 「能崩但查不出在哪一行」。
-keepattributes *Annotation*, InnerClasses, Signature, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization：保留 @Serializable 生成的序列化器（导入旧文件的未知子类降级依赖它）
-keepclassmembers class com.gohiking.** {
    *** Companion;
}
-keepclasseswithmembers class com.gohiking.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# ⚠⚠ 审查修复：**必须 keep 生成的 `<类名>$$serializer` 本体**。
#   `Companion.serializer()` 返回的就是这个类的单例，它由编译器生成；
#   R8 full mode 下不显式 keep 会被删除/改名 ⇒ **debug 正常、release 一旦导入/导出就崩**。
#   （原有两条规则只保了 Companion 与 `serializer(...)` 成员，覆盖不到该类本身。）
-keep,includedescriptorclasses class com.gohiking.**$$serializer { *; }
-dontnote kotlinx.serialization.**

# Room 生成的实现
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }

# 枚举常量的 name() 会被当作**协议值**落库或落导出文件：
#   trip.walkType（NORMAL / BLIND）、trip.stepSource（SENSOR_COUNTER…）、
#   trip.altitudeSource（GPS_ONLY / BAROMETER_FUSED）、blind_walk.targetKind、blind_walk.mode …
# 一旦常量名被混淆，已落库的数据在新版本里就再也认不出来（历史筛选失效、导出文件读不回来）。
# 因此保留本仓全部枚举的静态成员。
-keepclassmembers enum com.gohiking.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static ** $VALUES;
    public static ** *;
}
