# Codex Native

在 Android 手机上打开项目，让 Codex 读代码、改文件、执行命令。应用启动后直接进入原生聊天，重新打开时回到上次选中的会话。

[下载 APK 和安装说明](https://github.com/linainailiao-dev/codex-desktop-android/releases/latest) · [使用手册](docs/native-chat.md) · [构建 APK](docs/build.md) · [版本记录](CHANGELOG.md) · [安全说明](SECURITY.md)

## 下载安装

适用于 **Android 11 及以上、ARM64**。打开[下载页](https://github.com/linainailiao-dev/codex-desktop-android/releases/latest)，在 Assets 中选一个 APK。两包均支持首次安装，不用下载源码、另装 Termux 或先装旧版本。

| 你想用的功能 | 文件名结尾 | 建议下载前预留 |
| --- | --- | --- |
| 原生聊天、命令工具和桌面界面 | `arm64-release-full.apk` | 8 GB |
| 只用原生聊天和命令工具 | `arm64-release-native-full.apk` | 2 GB |

在手机「下载」里点 APK，按系统提示安装。如果系统询问安装权限，只给这次打开文件的浏览器或文件管理器授权。两个包使用同一应用 ID，只需安装一个。需要桌面时建议首次就选桌面整包。

**升级**请等待任务结束，保存草稿，在「更多 → 安全退出」后直接覆盖安装同签名版本。请勿卸载或清空数据。新版关闭了调试，需要用 `run-as` 备份旧版私有数据的用户请在升级前备份。

## 界面预览

| 对话首页 | 项目与会话 | 模型与供应商 | 设置 |
| :---: | :---: | :---: | :---: |
| [![新建对话、最近会话和输入栏](img/native/home.png)](img/native/home.png) | [![在项目下查看运行中的会话](img/native/sidebar.png)](img/native/sidebar.png) | [![管理订阅、官方 API 和自定义渠道](img/native/providers.png)](img/native/providers.png) | [![配置模型、指令和 Android 工具](img/native/settings.png)](img/native/settings.png) |

点击图片查看大图。预览图由实机截图经图像工具打码生成，账号、项目名和会话内容已隐藏，部分界面细节可能与实机略有差异。

## 第一次打开

1. **等待初始化。** 打开 Codex Native，首次解压可能需要几分钟。两个包默认都进入原生聊天。
2. **连接模型。** 打开「更多 → 模型与供应商」，登录 ChatGPT，或添加 OpenAI API Key。使用自定义服务时，请确认它支持 Responses API，并在渠道详情里选择模型。
3. **选一个项目。** 展开左侧栏，点「添加项目」，选择手机上的文件夹或新建目录。点项目右侧的写作图标，在这个目录里开始对话。

第一次可以先选「只读」，发一条这样的消息，看看 Codex 找到了哪些文件。

> 这个项目从哪里启动？请从入口文件开始，按执行顺序列出关键文件和函数，先不要改代码。

## 用手机跟进几个任务

一个会话在编译时，可以切到另一个项目查问题。运行中的会话会在原项目下高亮，遇到审批请求时显示「待确认」。点回那条会话就能处理，停止键只影响眼前的任务。多个会话同时修改同一文件可能互相覆盖。

- **带上文件。** 点回形针选择文件，长按可以引用文件夹。图片可以直接在对话里放大查看，其他文件交给系统应用打开。点 Markdown 网页链接可跳转到浏览器或关联应用。
- **看执行过程。** 点开命令摘要查看终端输出。需要补充要求时，在任务支持插话的情况下直接发送即可。
- **调整模型。** 点输入框下方的模型名，选择模型和思考强度。运行中切换后，后端确认的新设置从下一次模型请求生效。每条会话会记住自己的选择。
- **切换账号。** 所有任务结束后可切换渠道。各渠道独立设置默认模型，项目和会话共用。切换后继续发送消息，所需的对话上下文会交给新供应商。

桌面整包可从「更多 → 切换到桌面版」进入桌面。切换会停止正在运行的任务，请先保存工作。在独立原生版上覆盖桌面整包后，原生账号和会话仍在原生界面，桌面端使用独立目录，可能需要另行登录。

## 安装与构建说明

本分支包名为 `com.ai.ncode`，可以与上游的 `com.ai.codex` 并存。两个应用各自保存登录信息和会话，安装本分支不会自动迁移上游数据。

构建目标为 ARM64，最低 Android 11（API 30）。从 1.0.0.28 起，公开安装包使用关闭调试的 Release 构建。开发时仍可自行构建 Debug 版。请按[构建指南](docs/build.md)准备依赖和自己的签名密钥。源码不包含私钥或 OpenAI 专有桌面客户端。

## 来源与许可

Codex Native 是独立维护的 Android 分支，与 OpenAI 官方产品没有隶属关系。项目从 [JinShichang/codex-desktop-android 1.0.0.12](https://github.com/JinShichang/codex-desktop-android/tree/8cd7e78b84d55407b496d5649cc8bdf6d2786777) 分出。截至 2026-12-25，本分支已加入原生聊天、多会话、图片预览、渠道管理和会话恢复，详见[变更记录](CHANGELOG.md)。

Android 宿主和适配代码沿用 [GPL-3.0-or-later](LICENSE)。感谢 [FoldGPT](https://github.com/pironjulien/FoldGPT)、[Codex CLI](https://github.com/openai/codex)、[Termux](https://github.com/termux/termux-packages) 和 [dsh-Go](https://github.com/ccch1mneyyy/dsh-Go) 等项目的贡献者。各组件的许可和署名见[授权说明](LEGAL.md)、[第三方声明](THIRD_PARTY_NOTICES.md)和[手机控制组件声明](third-party/dsh-go-phone/THIRD_PARTY_NOTICES.md)。
