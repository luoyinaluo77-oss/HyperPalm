# HyperPadTouch Release ProGuard/R8 规则（GPL-3.0）
# 仅保留入口 Activity 与 Compose 运行时需要的属性；其余交由 Android 默认规则与各库 consumer rules 处理。

-keep class top.hyperpad.touch.MainActivity { *; }

# 保留源文件/行号信息以便配合 mapping.txt 还原崩溃堆栈
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin/Compose 协程与注解元数据
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature, Exceptions
