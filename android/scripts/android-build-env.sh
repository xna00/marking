#!/usr/bin/env bash
# 创建/复用 marking 安卓构建环境（镜像 + 常驻容器），幂等。
#   镜像：android/Dockerfile（自包含：JDK17 + Android SDK 36 + Gradle 8.13）
#   容器：marking-build，android/ 挂 /project，gradle 缓存卷 + 源码 init.d（国内 Maven 镜像）
# 用法：bash android/scripts/android-build-env.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
IMAGE="marking-build"
CONTAINER="marking-build"

if ! podman image exists "$IMAGE"; then
  echo "=== 构建镜像 $IMAGE ==="
  podman build -t "$IMAGE" -f "$ROOT/android/Dockerfile" "$ROOT/android"
fi

if ! podman container exists "$CONTAINER"; then
  echo "=== 创建容器 $CONTAINER ==="
  podman run -d --name "$CONTAINER" \
    -v "$ROOT/android:/project:z" \
    -v marking-gradle-cache:/root/.gradle \
    -v "$ROOT/android/init.d:/root/.gradle/init.d:ro" \
    "$IMAGE" sleep infinity
fi

echo "=== $CONTAINER 就绪 ==="
podman exec "$CONTAINER" gradle --version | grep -E "Gradle|JVM" | head -3
