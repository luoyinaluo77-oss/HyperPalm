#!/usr/bin/env bash
# 发布构建脚本：编译 Release，收集 APK / R8 mapping / 构建日志 / SHA256 对照，输出到 release-artifacts/<versionName>/
# 用法：在项目根目录或任意目录执行 `bash hyperpad-touch-app/scripts/build-release.sh`
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

# 从版本目录读取当前 versionName，保证产物、mapping 与日志目录一一对应
VERSION_NAME="$(sed -n 's/^versionName = "\(.*\)"/\1/p' gradle/libs.versions.toml | head -1)"
if [ -z "$VERSION_NAME" ]; then
  echo "无法从 gradle/libs.versions.toml 读取 versionName" >&2
  exit 1
fi
SAFE_VERSION="$(printf '%s' "$VERSION_NAME" | tr ' ' '-')"
OUT="$ROOT/../release-artifacts/$SAFE_VERSION"
mkdir -p "$OUT"

if [ -x ./gradlew ]; then
  GRADLE=./gradlew
else
  GRADLE=./gradlew.bat
fi

BUILD_LOG="$OUT/build.log"
# 内存紧张环境可通过 GRADLE_JVMARGS 覆盖 Gradle 守护进程堆参数（见 BUILDING.md）
EXTRA_ARGS=()
if [ -n "${GRADLE_JVMARGS:-}" ]; then
  EXTRA_ARGS+=("-Dorg.gradle.jvmargs=${GRADLE_JVMARGS}")
fi
"$GRADLE" assembleRelease --no-daemon --console=plain \
  -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease \
  "${EXTRA_ARGS[@]}" > "$BUILD_LOG" 2>&1 || { tail -n 40 "$BUILD_LOG"; exit 1; }

cp -f app/build/outputs/apk/release/app-release.apk "$OUT/app-release.apk"
cp -f app/build/outputs/mapping/release/mapping.txt "$OUT/mapping.txt" 2>/dev/null || true

cd "$OUT"
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum app-release.apk mapping.txt build.log > SHA256SUMS.txt
else
  shasum -a 256 app-release.apk mapping.txt build.log > SHA256SUMS.txt
fi
echo "Release artifacts -> $OUT"
cat SHA256SUMS.txt
