# Codex Native

本项目基于 [JinShichang/codex-desktop-android 1.0.0.12](https://github.com/JinShichang/codex-desktop-android/tree/8cd7e78b84d55407b496d5649cc8bdf6d2786777) 修改。2026-12-25 发布的源码版本 1.0.0.26 增加了原生聊天、多会话、文件附件、供应商管理和会话恢复，详见[变更记录](CHANGELOG.md)。Android 宿主及适配代码继续采用 [GPL-3.0-or-later](LICENSE)，第三方组件保留[各自的许可和署名](THIRD_PARTY_NOTICES.md)。

本分支的 Android 包名为 `com.ai.ncode`，使用独立签名，可以和原版 `com.ai.codex` 一起安装。首次安装请使用新版完整包。两款应用的私有数据相互独立，登录、项目授权和历史记录不会自动从原版迁入。新版内部的桌面和原生聊天共用一个后端环境。

https://github.com/user-attachments/assets/106fb10e-1151-4f02-9a93-da7b29ec0529

![Codex 在一加 13 上的界面和本地命令执行预览](img/1.webp)

Codex Android 是基于 FoldGPT 的独立适配项目，把 Linux ARM64 版 ChatGPT 桌面客户端带到 Android 上。它提供简体中文界面、启动全屏、共享存储项目，以及带屏幕边缘提示的前台手机操控。


> 点「Codex Native」直接进入原生聊天。长按图标可选择「Codex 桌面版」，原生聊天中也可以从「更多」切换。[首次使用和切换说明](docs/native-chat.md)

原生端左上角可展开侧边栏、添加项目和搜索历史对话。长按会话可以置顶、创建分支、重命名、复制标题或删除。点账号上方的「剩余额度」可查看各周期的剩余比例和重置时间。[会话管理和额度说明](docs/native-chat.md#管理会话)

点侧边栏底部的账号或「更多 → 模型与供应商」，可在[独立模型页](docs/native-chat.md#账号和设置)管理 ChatGPT 订阅、OpenAI API Key 和自定义 Responses 渠道。各供应商独立设置默认模型，共用项目和对话历史。点回形针进入系统文件选择器，长按可以引用文件夹。

点终端摘要可以展开命令列表，再点具体命令查看 Shell 输出。Codex 查看过的本地图片会直接在聊天里显示。长按文字可以选词、复制或引用。

点发送键旁的[模型名称](docs/native-chat.md#切换模型和思考强度)，在同一个浮层里选模型、拖动滑条调整思考强度，或点闪电切换 FAST。权限模式在回形针旁单独选择。顶部会显示任务阶段、当前工具、网络变化和 Codex 的重试提示。[了解权限模式和切换时机](docs/native-chat.md#在对话中切换权限)

## 功能亮点

- **把 Codex 桌面工作区带到手机上**：使用 Linux ARM64 桌面客户端，在手机上进行项目对话、阅读代码、修改文件和执行命令。
- **手机本地开发环境**：内嵌 Termux CLI 与命令工具配合，Debian 运行桌面前端，支持拉取项目、安装依赖和编译构建；可访问已授权的共享存储项目，适合随身继续开发。
- **ColorOS 17 灵动岛实时状态**：Codex 工作时展示思考、命令执行、文件修改等状态；操控手机时显示“看屏幕”“点击”“输入”等具体动作，无需一直停留在应用内查看。
- **通过 MCP 操控手机**：授权无障碍服务后，Codex 可读屏、点击、滑动和输入；提供任务状态悬浮窗，以及暂停、继续、接管和停止操作。
- **屏幕边缘动态光效**：手机操控期间以连续渐变光效提示工作状态，配合悬浮窗与灵动岛，让当前操作更直观。
- **高刷新率与中文输入**：随系统实际显示模式同步刷新率；提供简体中文界面，并优化系统输入法、焦点保持和键盘遮挡适配。
- **Android 工具与配置共享**：提供图形自动/兼容/加速模式和日志导出；通过系统文件选择器授权整个 `.codex` 目录，供独立 CC Switch 等应用读写配置。当前改动的跨应用读写及其他 GPU 实机表现待验证。

灵动岛展示由系统决定，实际帧率受系统设置、温控和负载影响。项目命令与桌面渲染在手机上运行，模型推理由在线服务完成。[实时状态与光效说明](docs/live-status-and-edge-glow.md) · [兼容性与验证范围](docs/compatibility.md)

## 使用说明

- **重要提醒**:请在手机开发者选项中，打开**停止限制子进程**选项，否则可能会导致使用过程中被系统强制终止。，因为agent工具在工作时会创建大量子进程

    如果没有这个选项，请用adb执行以下两条命令：
    ```bash
    device_config set_sync_disabled_for_tests persistent
    device_config put activity_manager max_phantom_processes 999999999
    ```

    
- 1.0 架构的**完整 APK**内含 Termux 后端和 Debian 桌面环境，无需另装 Termux。升级包适用于已经初始化过 Debian 的设备；首次安装请使用完整包。
- 首次用普通图标完成运行环境初始化，进入原生聊天后可在「更多 → 模型与供应商」中登录。长按图标可打开桌面版。
- 设置调整在应用快捷方式中（App Shortcuts）长按APP图标可以看到Android工具和Codex设置选项。
- 界面太小可以在顶部视图倒数第四项放大，手机一般放大到200%较为合适。
- 怎么删除对话或项目？双指同时点击一个位置就是鼠标右键，然后在右键菜单中删除对话或项目。
- 创建项目选目录，或聊天输入框「＋ → 选择文件和文件夹」，都会打开 Android 浮窗。在「书签」中可直接进入 Codex Projects、下载、相册、SDCard 和 Codex 内置 Termux 根目录。点名称预览媒体，勾选文件和目录后再点「引用」。
- 「视图 → 打开终端」进入项目所在目录的 Termux Bash，可以直接执行 `codex --version`。桌面的视频预览在 KGSL 可用并通过解码探测时使用 Termux:VA；Android 工具中的「兼容模式」保留软件渲染。
- 竖屏比较拥挤的界面可以旋转手机切横屏
- 不建议使用内存低于12GB的手机运行它，也不建议使用安卓版本低于15的手机运行它。


## 推荐搭配安卓版 CC Switch

<table>
  <tr>
    <td width="33%"><img src="img/ccswitch1.jpg" alt="CC Switch 与 Codex 搭配使用" width="100%" /></td>
    <td width="33%"><img src="img/ccswitch2.jpg" alt="CC Switch 服务商配置列表" width="100%" /></td>
    <td width="33%"><img src="img/ccswitch3.jpg" alt="CC Switch 自定义配置" width="100%" /></td>
  </tr>
</table>

推荐使用 [CC Switch Android](https://github.com/JinShichang/cc-switch-android) 管理多套服务商配置，切换 API 地址、API Key 和模型。它作为独立 Android 应用运行，通过系统文件选择器获得 Codex 配置目录的读写授权，无需 Root。

Codex v71 后已加入 DocumentsProvider，可向 CC Switch 提供整个 `.codex` 目录：

1. 启动一次 Codex Native，完成运行环境和配置目录初始化，然后安全退出。
2. 在 CC Switch 中点击“连接配置目录”，从系统文件选择器进入 **Codex Native → .codex**，选择“使用此文件夹”并授权。
3. 保存并应用服务商配置后，重新启动 Codex Native，建立新会话确认配置生效。

CC Switch 的安装包、使用说明和功能范围见其[项目主页](https://github.com/JinShichang/cc-switch-android)。

## 架构

- **Android 宿主**负责显示、触摸、键盘和运行时启停，通过内嵌的 Termux:X11 显示桌面客户端。
- **桌面前端**使用 PRoot 提供 Debian 用户空间，运行 Linux ARM64 桌面客户端。
- **原生聊天前端**使用 Android 系统控件，通过标准输入输出直接连接内嵌 CLI 的 `app-server`，复用已有配置和会话。两种前端分时使用同一套本地环境。
- **本地后端**使用 APK 内嵌的 Termux 社区版 Codex CLI，在 Android 应用 UID 下运行命令与工具；宿主通过 stdio 中继对接，不再维护自建执行器或 Codex Rust 补丁。模型推理由在线服务完成。
- **手机操控**通过本机 MCP 接入 Codex。前台读屏、点击和输入由 Android 无障碍服务执行，Root 功能单独授权。

Android 安装包名为 `com.ai.ncode`，Java 类和 JNI 使用原命名空间 `com.ai.codex`。[架构文档](docs/architecture.md) · [Termux 后端包清单](runtime/termux/packages.lock.json)

## 使用 Agent 部署

建议在电脑上克隆仓库，用能读源码、运行终端命令的编程 Agent 协助部署。构建涉及 Android SDK、NDK、原生库、锁定的 Termux 包和 Debian 桌面环境。桌面客户端需从 OpenAI 单独获取，并与仓库中的适配版本匹配。原生构建建议在 Linux 或 WSL 的 Linux 文件系统中进行。[构建指南](docs/build.md)

可直接把部署提示词交给 Agent，并附上你的构建系统、手机型号和 Android 版本。[Agent 部署指南](docs/agent-deployment.md)

公开源码从零构建并完成首次安装的全流程仍待验证。构建候选 APK 与准备完整运行环境是两个步骤。[候选包构建流程](docs/build-candidate.md) · [一加 13 兼容性与验证](docs/compatibility.md)

## 欢迎加入QQ群讨论

<img src="img/qqgroup.jpg" alt="QQ 交流群二维码" width="40%" />

## 许可证

宿主及适配代码沿用 GPL-3.0-or-later。第三方组件保留各自的许可证和署名，桌面客户端由用户单独取得。[项目许可证](LICENSE) · [授权说明](LEGAL.md) · [第三方声明](THIRD_PARTY_NOTICES.md) · [手机操控上游声明](third-party/dsh-go-phone/THIRD_PARTY_NOTICES.md)

## 参考项目与致谢

感谢以下项目的作者和贡献者，他们的源码、实现和文档为这次移植提供了基础和参考。

- Android 宿主和桌面适配基于 Julien Piron 的 [FoldGPT](https://github.com/pironjulien/FoldGPT)。
- 本地后端使用 [Termux Packages](https://github.com/termux/termux-packages) 分发的 [OpenAI Codex](https://github.com/openai/codex)，Linux 桌面打包调研参考了 [codex-desktop-linux](https://github.com/ilysenko/codex-desktop-linux)。
- 前台手机操控移植自 [dsh-Go](https://github.com/ccch1mneyyy/dsh-Go)，其中部分实现源自 [Phase](https://github.com/CikeSeven/phase) 和 [DSHA](https://github.com/DSH-APP/DSHA)。设备命令白名单也参考了 DSHA。
- Android 原生实时通知参考了 [Duck Detector Refactoring](https://github.com/eltavine/Duck-Detector-Refactoring)，支持 Android 16 及以上的 Live Updates；是否显示为灵动岛或超级岛由系统和用户设置决定。
- 早期终端调研参考了 [Operit](https://github.com/AAswordman/Operit) 和 [OperitTerminalCore](https://github.com/AAswordman/OperitTerminalCore)。
- 显示与 Linux 环境使用 [Termux:X11](https://github.com/termux/termux-x11)、[PRoot](https://github.com/termux/proot)、[Debian](https://www.debian.org/)、[Mesa](https://www.mesa3d.org/)、[libandroid-shmem](https://github.com/termux/libandroid-shmem) 和 [talloc](https://talloc.samba.org/)。构建参考了 [Termux Packages](https://github.com/termux/termux-packages)。
- 在支持的设备上，桌面视频预览通过 lfdevs 的 [Termux:VA](https://github.com/lfdevs/termux-va) 调用 Android MediaCodec 进行硬件解码。Debian 端使用配套的 [Mesa for Android Container](https://github.com/lfdevs/mesa-for-android-container) 提供的 VA-API 驱动。
- 设备连接使用 [libadb-android](https://github.com/MuntashirAkon/libadb-android) 和 [Shizuku API](https://github.com/RikkaApps/Shizuku-API)。安装和音频相关组件参考或使用了 [Apache Commons](https://commons.apache.org/) 和 [PulseAudio](https://www.freedesktop.org/wiki/Software/PulseAudio/)。
