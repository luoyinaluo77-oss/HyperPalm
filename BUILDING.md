# 构建与发布产物对照说明

本文档说明 HyperPalm Android App 与用户态守护进程 `palmd` 的构建环境、依赖与产物归档规则。

> 当前版本号不在本文档重复写死，唯一来源为：
> - **App**：`hyperpad-touch-app/gradle/libs.versions.toml`（`versionName` / `versionCode`）
> - **模块**：`hyperpad-touch-module/module.prop`（`version` / `versionCode`）

## 1. Android App 工具链与依赖

| 项目 | 配置来源 / 版本 | 说明 |
|---|---|---|
| JDK | 21 | `sourceCompatibility` / `targetCompatibility` 均为 21（`miuix-nav` 的 `entry` 为 inline 且库字节码为 JVM 21） |
| Gradle | 9.3.1 | Wrapper 固定版本并在 `gradle-wrapper.properties` 中校验分发包 SHA-256 |
| AGP / Kotlin | `libs.versions.toml` | AGP 9.1.0、Kotlin / Compose Compiler 2.4.20 |
| SDK | `libs.versions.toml` | `compileSdk 37` / `targetSdk 36` / `minSdk 26` |
| 核心依赖 | `libs.versions.toml` | `activity-compose`、`miuix-ui`、`miuix-glass`、`miuix-preference`、`miuix-nav`、`miuix-icons-symbol` |

## 2. App 构建命令

```sh
cd hyperpad-touch-app
cp local.properties.example local.properties    # 填写本机 sdk.dir；签名凭据可选
./gradlew assembleRelease \
  -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease
```

Windows 下使用 `gradlew.bat`。`local.properties` 含本机路径与签名凭据，已被 `.gitignore` 忽略。

内存紧张环境可用低内存 JVM 参数：

```sh
GRADLE_JVMARGS="-Xmx896m -XX:MaxMetaspaceSize=512m -XX:ReservedCodeCacheSize=64m -XX:+UseSerialGC" \
  bash scripts/build-release.sh
```

## 3. APK / R8 Mapping / 日志成组归档

Release 构建已开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`（规则见 `app/proguard-rules.pro`）。运行 `bash scripts/build-release.sh` 会自动将同一次构建的三类产物收集到 `release-artifacts/<versionName>/`（已被 `.gitignore` 忽略）并生成 `SHA256SUMS.txt`：

| 文件 | 用途 |
|---|---|
| `app-release.apk` | 安装包 |
| `mapping.txt` | R8 混淆映射，用于还原崩溃堆栈 |
| `build.log` | 工具链与任务日志，用于核对构建来源 |
| `SHA256SUMS.txt` | 校验清单（`sha256sum -c SHA256SUMS.txt`） |

同步发布模块前需将新 APK 复制到 `hyperpad-touch-module/app/HyperPadTouch.apk`，并核对模块版本号与重新打包的 `.zip` 是否一致。

## 4. 算法、守护进程与回归基线

- 构建 `palmd-arm64` 及测试目标需 Zig 0.13.0：
  ```sh
  ZIG=<path-to-zig-0.13.0> node algo/build.js all
  ```
- 离线回归基线（覆盖 JS 合成用例、C `casual` 用例、`r45/r46`、`s2a–s2h` 及归档书写数据集的 C/JS 一致性）：
  ```sh
  node algo/run_baseline.js --assert
  ```
- 若本机无法直接运行原生测试产物，`algo/wasi_run.js` 可经 Node WASI 运行 `algo/build/*.wasm`。
