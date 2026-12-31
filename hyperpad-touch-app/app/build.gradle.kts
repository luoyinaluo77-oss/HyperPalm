import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// 签名凭据不写进仓库：优先 local.properties（.gitignore 中），其次环境变量。
// 四项不齐则退回 AGP 默认 debug key，保证任何人 clone 下来都能直接构建。
val localProps = Properties()
run {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { localProps.load(it) }
}
fun signingValue(propKey: String, envKey: String): String? =
    localProps.getProperty(propKey) ?: System.getenv(envKey)

val storePath = signingValue("signing.storeFile", "MYMODULE_STORE_FILE")
val storePass = signingValue("signing.storePassword", "MYMODULE_STORE_PASSWORD")
val aliasName = signingValue("signing.keyAlias", "MYMODULE_KEY_ALIAS")
val keyPass = signingValue("signing.keyPassword", "MYMODULE_KEY_PASSWORD")
val hasCustomSigning = storePath != null && storePass != null && aliasName != null && keyPass != null

android {
    namespace = "top.hyperpad.touch"
    compileSdk = libs.versions.compileSdk.get().toInt()

    signingConfigs {
        if (hasCustomSigning) {
            create("custom") {
                storeFile = file(storePath!!)
                storePassword = storePass
                keyAlias = aliasName
                keyPassword = keyPass
            }
        }
    }

    defaultConfig {
        applicationId = "top.hyperpad.touch"
        minSdk = libs.versions.minSdk.get().toInt()
        // Android 15 起 targetSdk <= 34 会被强制加不透明系统栏底，任务快照出现黑/白条
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()
    }

    buildTypes {
        getByName("debug") {
            if (hasCustomSigning) signingConfig = signingConfigs.getByName("custom")
        }
        getByName("release") {
            // 发布包开启 R8 混淆与资源压缩，保留 mapping 供崩溃堆栈还原（见 BUILDING.md）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasCustomSigning) signingConfig = signingConfigs.getByName("custom")
        }
    }

    compileOptions {
        // miuix-nav 的 entry 路由注册是 inline 函数且库字节码为 JVM target 21，
        // 模块目标低于 21 时编译器拒绝内联，因此本项目统一以 21 编译。
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { compose = true }
    packaging { resources.excludes.add("/META-INF/{AL2.0,LGPL2.1}") }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21) }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.glass)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.icons.symbol)
}
