#!/usr/bin/env bash
# 构建安卓 APK（默认 debug；可传 release）。确保构建容器存在（幂等）。
# 用法：bash android/scripts/android-build.sh [debug|release]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
VARIANT="${1:-debug}"
case "$VARIANT" in
  debug|release) ;;
  *) echo "未知变体: $VARIANT（可选 debug|release）" >&2; exit 1 ;;
esac
TASK="assemble${VARIANT^}"   # debug→assembleDebug, release→assembleRelease

echo "=== 构建 ${TASK} ==="
# 确保构建容器 marking-build 存在（镜像见 android/Dockerfile，建容器见 android-build-env.sh）
bash "$SCRIPT_DIR/android-build-env.sh" >/dev/null
podman exec marking-build bash -c "cd /project && gradle :app:${TASK} --console=plain"

APK="$ROOT/android/app/build/outputs/apk/$VARIANT/app-$VARIANT.apk"
echo "=== 完成: $APK ==="
echo "=== 安装（一条命令）: adb -s <设备序列号> install -r \"$APK\""
