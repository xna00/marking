# Marking 安卓构建镜像（自包含，不依赖外部 localhost/*-build）。
#   构建：podman build -t marking-build -f android/Dockerfile android/
#   建容器：podman run -d --name marking-build \
#             -v $PWD/android:/project:z -v marking-gradle-cache:/root/.gradle \
#             -v $PWD/android/init.d:/root/.gradle/init.d:ro \
#             marking-build sleep infinity
#           （或直接 bash android/scripts/android-build-env.sh，幂等）
#   用法：podman exec marking-build bash -c 'cd /project && gradle :app:assembleDebug :app:assembleRelease'
#   依赖：JDK 17（JavaVersion 17）+ Android SDK 36（compileSdk 36）+ Gradle 8.13（AGP 8.12.2 兼容）。
#   无 native：不装 NDK/CMake。
#   依赖仓库：国内 Maven 镜像走 android/init.d/00-mirrors.gradle（阿里云优先+腾讯兜底+jitpack 直连），
#   挂载到容器 /root/.gradle/init.d/，避免依赖官方源慢/不稳。
#   注意：指令与 LatticeIME android/Dockerfile 保持一致，podman 按层哈希复用本机已有
#   lattice-build 缓存，首次构建无需重新下载 SDK/Gradle（若缓存失效，Gradle 走腾讯云镜像）。
FROM docker.io/library/eclipse-temurin:17-jdk-jammy

# 解压/下载工具（基础镜像未含 unzip）。
# 先换国内 apt 源（阿里云 Ubuntu 镜像）：archive/security.ubuntu.com 国内极慢（实测 ~0.1MB/s），
# 换阿里云后 apt 索引/包下载提速数十倍，是构建耗时的大头。
RUN sed -i -E 's#https?://(archive|security)\.ubuntu\.com/ubuntu#http://mirrors.aliyun.com/ubuntu#g' /etc/apt/sources.list \
 && apt-get update \
 && apt-get install -y --no-install-recommends unzip curl ca-certificates \
 && rm -rf /var/lib/apt/lists/*

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    PATH=$PATH:/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools

# Android cmdline-tools（sdkmanager，固定版本可复现）
ARG SDK_TOOLS=12266719
RUN mkdir -p "$ANDROID_HOME/cmdline-tools" \
 && curl -fsSL -o /tmp/tools.zip \
      "https://dl.google.com/android/repository/commandlinetools-linux-${SDK_TOOLS}_latest.zip" \
 && unzip -q /tmp/tools.zip -d "$ANDROID_HOME/cmdline-tools" \
 && mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest" \
 && rm /tmp/tools.zip

# SDK 组件（platform-tools + android-36 + build-tools 36）+ 接受许可
RUN yes | sdkmanager --licenses \
 && sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0"

# Gradle 8.13（容器内直接 `gradle` 无需 wrapper 下载；腾讯云镜像加速）
ARG GRADLE_VERSION=8.13
RUN curl -fsSL -o /tmp/gradle.zip \
      "https://mirrors.cloud.tencent.com/gradle/gradle-${GRADLE_VERSION}-bin.zip" \
 && unzip -q /tmp/gradle.zip -d /opt \
 && rm /tmp/gradle.zip \
 && ln -s "/opt/gradle-${GRADLE_VERSION}/bin/gradle" /usr/local/bin/gradle

WORKDIR /project
CMD ["gradle", "--version"]
