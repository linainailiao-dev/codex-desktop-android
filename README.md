# Codex Native

在 Android 手机上打开项目，让 Codex 读代码、改文件、执行命令。应用启动后直接进入原生聊天，重新打开时回到上次选中的会话。

[下载 APK 和安装说明](https://github.com/linainailiao-dev/codex-desktop-android/releases/latest) · [使用手册](docs/native-chat.md) · [构建 APK](docs/build.md) · [版本记录](CHANGELOG.md) · [安全说明](SECURITY.md)

## 下载安装

适用于 **Android 11 及以上的 ARM64 手机**，建议预留 2 GB 内部存储空间。

1. 打开[下载页](https://github.com/linainailiao-dev/codex-desktop-android/releases/latest)，点「下载 Codex Native 原生完整版 APK」。安装包约 271 MiB，首次安装和升级都用这一个文件。
2. 在手机「文件管理 → 下载」里点 APK，按系统提示安装。如需允许安装未知应用，请先确认来源，仅给当前浏览器或文件管理器授权。
3. 安装包内置 Codex CLI 和 Termux 运行环境。无需下载源码、安装上游应用或另装桌面镜像。

**升级**请等待任务结束，保存草稿，在「更多 → 安全退出」后直接覆盖安装同签名版本。请勿卸载或清空数据。新版关闭了调试，需要用 `run-as` 备份旧版私有数据的用户请在升级前备份。

## 界面预览

| 对话首页 | 项目与会话 | 模型与供应商（旧版） | 设置 |
| :---: | :---: | :---: | :---: |
| [![新建对话、最近会话和输入栏](img/native/home.png)](img/native/home.png) | [![在项目下查看运行中的会话](img/native/sidebar.png)](img/native/sidebar.png) | [![管理订阅、官方 API 和自定义渠道](img/native/providers.png)](img/native/providers.png) | [![配置模型、指令和 Android 工具](img/native/settings.png)](img/native/settings.png) |

从 1.0.0.29 起，「模型与供应商」与设置页采用相同的分组列表，当前渠道标有「当前」。第三张图保留旧版界面供参考。

点击图片查看大图。预览图由实机截图经图像工具打码生成，账号、项目名和会话内容已隐藏，部分界面细节可能与实机略有差异。

## 第一次打开

1. **等待初始化。** 打开 Codex Native，首次解压可能需要几分钟。完成后会进入原生聊天。
2. **连接模型。** 打开「更多 → 模型与供应商」，登录 ChatGPT、从 JSON 添加账号，或配置 API 渠道。使用自定义服务时，请确认它支持 Responses API，并在渠道详情里选择模型。
3. **选一个项目。** 展开左侧栏，点「添加项目」，选择手机上的文件夹或新建目录。点项目右侧的写作图标，在这个目录里开始对话。

第一次可以先选「只读」，发一条这样的消息，看看 Codex 找到了哪些文件。

> 这个项目从哪里启动？请从入口文件开始，按执行顺序列出关键文件和函数，先不要改代码。

## 从 JSON 开启 BPS 直连

打开「模型与供应商 → 从 JSON 添加账号」，选择自己的登录文件，开启「BPS 直连」并点「读取 BPS 模型」。保存后点「使用此账号」。已有独立账号可以直接点进账号详情设置，无需重复添加。

直连无需部署服务器，需要账号具备 BPS 权限。普通 Codex 登录未获授权时，可补充同一账号的 Excel 授权 JSON。详见[直连设置和授权更新](docs/native-chat.md#bps-直连)。

## 连接 Sub2API

在「模型与供应商 → 添加 Sub2API」填入你使用的站点地址和站点签发的 API Key。点「获取 Codex 模型目录」，选中模型并保存，再点「使用此渠道」。如果站点只提供普通模型列表，可改用「获取模型」或手动添加模型 ID。

站点已启用 [Excel / BPS](https://github.com/ranxi2001/sub2api/blob/63fc70155a52fb19174fde4d874a587946d33c9c/docs/excel-bps.md) 时，可以在这个渠道开启「BPS 兼容模式」。点对话输入栏旁的圆环查看站点额度。[账号导入、配置示例和使用限制](docs/native-chat.md#从-json-添加账号)见使用说明。

## 用手机跟进几个任务

一个会话在编译时，可以切到另一个项目查问题。运行中的会话会在原项目下高亮，遇到审批请求时显示「待确认」。点回那条会话就能处理，停止键只影响眼前的任务。多个会话同时修改同一文件可能互相覆盖。

- **手机操控。** 在「设置 → 手机操控」中开启 Skydive 实时看屏。优先使用已连接的 Root 进行多指触控，也可以使用无障碍。需要系统屏幕共享授权和支持 Skydive 的 ChatGPT 账号。[连接和隐私说明](docs/native-chat.md#手机操控与-skydive)
- **输入预测。** 回复结束后，输入框可能显示一句灰色建议。按回车填入草稿，直接打字就能忽略。预测可能额外使用模型额度，可在「设置 → 输入预测」关闭。[查看说明](docs/native-chat.md#输入预测)
- **带上文件。** 点回形针选择文件，长按可以引用文件夹。图片可以放大查看。点源码卡片可在工作台只读预览，带行号的链接可直接定位。其他文件沿用系统打开方式。
- **看执行过程。** 展开具体命令，查看带语法高亮的 Shell 和代码输出。点改动卡片可以直接打开文件。需要补充要求时，在任务支持插话的情况下直接发送即可。
- **打开工作台。** 点输入框下方的横杠，工作台会悬浮在聊天上方。上拉可全屏，半屏时点面板外即可收起。可以在当前项目运行 Bash 命令、阅读子代理会话、查看网页来源或浏览代码。点「文件」直接进入项目目录，点「会话文件」查看最近涉及的源码。[工作台使用说明](docs/native-chat.md#底部工作台)
- **批量管理会话。** 点侧边栏顶部的「多选」，按会话或项目勾选。可批量置顶、取消置顶、复制标题或删除。点「仅看已选」核对清单。[查看多选范围](docs/native-chat.md#多选会话)。
- **查看用量。** 任务结束后，回复下方会显示本轮 Token 和耗时。点模型右侧的圆环查看上下文占用、缓存命中率及账号额度，打开「设置 → 用量统计」查看趋势和模型排行。
- **管理插件。** 在「设置 → 插件」搜索插件，查看开发者、来源和包含的功能，确认后再安装。
- **调整模型。** 点输入框下方的模型名，选择模型、思考强度或 FAST。运行中切换后，后端确认的新设置从下一次模型请求生效。切换会话或重启应用后会恢复已保存的选择。[FAST 使用说明](docs/native-chat.md#fast-加速模式)
- **切换账号。** 所有任务结束后可切换渠道。各渠道独立设置默认模型，项目和会话共用。切换后继续发送消息，所需的对话上下文会交给新供应商。
- **删除账号。** 在「模型与供应商」点独立账号或渠道旁的垃圾桶，核对名称后确认。项目和会话记录会保留。[查看删除范围](docs/native-chat.md#删除本机账号或渠道)。

## 安装与构建说明

[模块与数据流](docs/architecture.md) · [Skydive 动作对照](docs/performance/1.0.0.54/README.md) · [1.0.0.53 性能与语言对照](docs/performance/1.0.0.53/README.md) · [1.0.0.52 性能对照](docs/performance/1.0.0.52/README.md) · [复现实验](tools/performance/README.md)

原生完整版不含桌面客户端和 Linux 镜像。已在本应用中初始化桌面环境的用户升级后仍使用原目录。

本分支包名为 `com.ai.ncode`，可以与上游的 `com.ai.codex` 并存。两个应用各自保存登录信息和会话，安装本分支不会自动迁移上游数据。

构建目标为 ARM64，最低 Android 11（API 30）。从 1.0.0.28 起，公开安装包使用关闭调试的 Release 构建。开发时仍可自行构建 Debug 版。请按[构建指南](docs/build.md)准备依赖和自己的签名密钥。源码不包含私钥或 OpenAI 专有桌面客户端。

## 来源与许可

Codex Native 是独立维护的 Android 分支，与 OpenAI 官方产品没有隶属关系。项目从 [JinShichang/codex-desktop-android 1.0.0.12](https://github.com/JinShichang/codex-desktop-android/tree/8cd7e78b84d55407b496d5649cc8bdf6d2786777) 分出。截至 2026-12-25，本分支已加入原生聊天、多会话、图片预览、渠道管理和会话恢复，详见[变更记录](CHANGELOG.md)。

Android 宿主和适配代码沿用 [GPL-3.0-or-later](LICENSE)。感谢 [FoldGPT](https://github.com/pironjulien/FoldGPT)、[Codex CLI](https://github.com/openai/codex)、[Termux](https://github.com/termux/termux-packages) 和 [dsh-Go](https://github.com/ccch1mneyyy/dsh-Go) 等项目的贡献者。各组件的许可和署名见[授权说明](LEGAL.md)、[第三方声明](THIRD_PARTY_NOTICES.md)和[手机控制组件声明](third-party/dsh-go-phone/THIRD_PARTY_NOTICES.md)。
