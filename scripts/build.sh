#!/usr/bin/env bash
# 统一安卓构建入口：环境有 gradle 就直接用（CI：setup-gradle 装了 8.13）；
# 环境没有 gradle 就走 android/scripts/android-build.sh（本地 podman 容器，容器内 gradle 8.13）。
# 用法：bash scripts/build.sh [debug|release]   默认 release
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
VARIANT="${1:-release}"
case "$VARIANT" in
  debug|release) ;;
  *) echo "未知变体: $VARIANT（可选 debug|release）" >&2; exit 1 ;;
esac
TASK="assemble${VARIANT^}"   # debug→assembleDebug, release→assembleRelease

if command -v gradle >/dev/null 2>&1; then
  echo "=== 检测到 gradle（$(gradle --version 2>/dev/null | sed -n '1p')），直接用 ==="
  (cd "$ROOT/android" && gradle ":app:${TASK}" --console=plain)
  APK="$ROOT/android/app/build/outputs/apk/$VARIANT/app-$VARIANT.apk"
  echo "=== 完成: $APK ==="
  echo "=== 安装（一条命令）: adb -s <设备序列号> install -r \"$APK\""
else
  echo "=== 未检测到 gradle，走 android/scripts/android-build.sh（容器内 gradle） ==="
  bash "$ROOT/android/scripts/android-build.sh" "$VARIANT"
fi
