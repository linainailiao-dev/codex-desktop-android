# 构建 Codex Native APK

当前安装包名为 `com.ai.ncode`，Java 命名空间为 `com.ai.codex`。本分支使用独立签名。原版 `com.ai.codex` 可以保留，首次请安装完整包。以后为此分支编译更新包时，沿用第一次生成的签名密钥。

在 Linux 或 WSL 的 Linux 文件系统构建。需要 Python 3.12 及以上、Java 21、Android SDK 37、Build Tools 36.0.0、NDK 29.0.14206865、CMake 3.22.1 和 Gradle 9.7.1。源码不含桌面客户端、完整 Debian 归档、已编译原生库或签名私钥。

## 准备内嵌 Termux

在仓库根执行：

```bash
python3 -B tools/termux/download_runtime.py --lock runtime/termux/packages.lock.json --cache work/termux-debs
python3 -B tools/termux/package_runtime.py --lock runtime/termux/packages.lock.json --cache work/termux-debs --output work/termux-assets
```

下载器严格使用锁文件中的版本、大小与 SHA-256。更新 CLI 时应重新审查 Termux 索引与完整依赖闭包，再更新锁文件；不要修改锁文件的哈希以接受一个未知下载。

## 准备桌面资源

原生输入分为五个 Debian/PRoot 库和 `libXlorie.so`。可以从源码构建，或用 [recover-apk-inputs.py](../tools/workstation/recover-apk-inputs.py) 从显式指定且哈希、签名匹配的已发布 APK 恢复这六个原生库。该工具不提取旧执行器、账号或手机数据。

默认使用 NDK 构建安装器。已有同版本、来源和签名已核验的安装器库时，构建命令可加 `--install-jni work/native/installer`。目录下的 `arm64-v8a/` 需包含 `libcodex-install.so`、`libcodex-device-files.so`、`libcodex-termux.so` 三个文件。修改对应 C 源文件后应重新编译。

完整镜像由 [build-phone-image.py](../tools/install/build-phone-image.py) 从 Debian 基础归档、Mesa 归档和经过签名索引认证的官方桌面包组装。它生成 `phone-runtime` 和 `desktop-client` 资源。桌面资源更新也可用 [desktop_payload.py](../tools/termux/desktop_payload.py) 从干净的 `usr/lib/chatgpt` 目录生成。不要使用已登录的手机文件系统打包。

完整自动组装见 [手动 Actions 构建](manual-release.md)。桌面来源和各输入哈希保存在构建计划及组件清单中。

### 复用相同版本的安装器库

默认使用 NDK 编译安装器。如果已有经过签名和内容校验的同版本构建产物，可在构建命令中加 `--install-jni /absolute/installer`，或在 Gradle 中使用 `-PcodexInstallJni=/absolute/installer`。目录中只应包含 `arm64-v8a` 下的 `libcodex-install.so`、`libcodex-device-files.so` 和 `libcodex-termux.so`。修改相应 C 源码后需要重新编译。

## 准备视频组件

设置 `ANDROID_HOME` 后运行 `python3 -B tools/video/acquire.py --sdk "$ANDROID_HOME" --cache work/media-inputs --output work/video`。生成的 Mesa/EGL 归档、编解码服务和许可文件只打包一次。已有固定上游源码、Mesa 归档及 Debian libegl1 包时可离线使用 `tools/video/prepare.py --help`。构建器默认使用 `work/video`，也可通过 `--video-inputs` 指定目录。

## 编译与签名

1.0.0.7 的 Zink + VA KGSL 方案需向视频构建器提供已校验的 `--va-gallium`；来源、补丁和构建方式见 [视频驱动输入](../tools/video/README.md)。未指定时保留原 VA 方案。

`version.properties` 是版本的唯一来源。`major.minor.patch.build` 对应主版本、次版本、修订、构建，例如 `1.0.0.7`；Android `versionCode` 独立递增，1.0.0.28 对应 126。增加构建号时也必须增加 versionCode，不能重置为 1。

构建原生完整版选择 `--variant release --native-full`，由 `assembleRelease` 生成关闭调试的 ARM64 完整包。使用 `--variant debug` 可生成便于开发和 `run-as` 调试的版本。两种变体使用相同的应用 ID，覆盖安装需要相同的签名身份。

```bash
export ANDROID_HOME=/absolute/path/android-sdk
export JAVA_HOME=/absolute/path/jdk-21
export CODEX_SIGNING_KEYSTORE=/absolute/private/path/ncode-debug.p12
export CODEX_SIGNING_KEY_ALIAS=ncode
export CODEX_SIGNING_CERT_SHA256="$(cat config/android/signing-certificate.sha256)"
python3 -B tools/termux/build_apk.py \
  --runtime-jni work/native/runtime --x11-jni work/native/x11 \
  --termux-assets work/termux-assets --desktop-assets work/phone-image/assets \
  --phone-image-assets work/phone-image/assets --variant release --native-full \
  --sdk "$ANDROID_HOME" --gradle /absolute/path/gradle \
  --certificate-sha256 "$CODEX_SIGNING_CERT_SHA256" --output work/candidate
```

密码和别名使用 `CODEX_SIGNING_STORE_PASSWORD`、`CODEX_SIGNING_KEY_PASSWORD` 和 `CODEX_SIGNING_KEY_ALIAS` 环境变量。仓库只保留 Codex Native 的公开证书指纹。保管好密钥和密码，不要提交到仓库。独立生成密钥时，请改用相应的证书指纹和别名。

- **原生完整版**使用 `--native-full`，包含 Termux 和 Codex CLI。保留桌面与镜像的描述文件用于已有桌面安装的兼容检查，排除桌面客户端归档及 Linux 镜像。首次启动在应用私有目录创建独立的原生环境。
- **桌面整包**将 `--native-full` 换成 `--full`，在 Debian 镜像中存一份桌面。桌面客户端及预配置镜像的分发需要独立授权，仓库的 GPL 许可未覆盖这些资源。
- **小更新包**使用 `--hotfix-base` 指定运行环境相同的完整包。新设备应使用上面两种完整包之一。

构建器运行 Java/Kotlin 单元测试、签名检查、16 KiB 对齐检查和 APK 资源绑定检查，输出 APK 与 `build-report.json`。这些主机检查不等于真机启动或模型任务验收。

[测试](../tests/README.md) · [架构](architecture.md)
