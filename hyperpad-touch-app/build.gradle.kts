// 顶层构建文件：AGP / Kotlin / Compose 编译器插件版本统一由 gradle/libs.versions.toml 管理。
// 升级时三个版本号要一起核对（尤其是 Kotlin 与 Compose Compiler 的匹配）。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
