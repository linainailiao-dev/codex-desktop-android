# 运行架构

应用安装包名为 `com.ai.ncode`。宿主类与 JNI 仍使用 `com.ai.codex` 命名空间。原生完整版从桌面图标进入聊天，使用应用 UID 运行内嵌 Termux 和 Codex CLI。普通聊天无需启动 Debian、PRoot、X11 或 Electron。

## 原生会话的数据流

```mermaid
flowchart LR
    UI[NativeChatActivity] -->|用户操作| Service[NativeChatService]
    Service --> Engine[NativeEngine 串行队列]
    Engine <--> Transport[transport.AppServer]
    Transport <--> CLI[Termux Codex CLI]
    Engine --> Workspace[ChatWorkspace]
    Workspace --> Session[ChatSession]
    Session --> Progress[session.TurnProgress]
    Session --> Timeline[timeline.Timeline]
    Timeline --> Stream[timeline.StreamingText]
    Stream --> Snapshot[不可变消息快照]
    Timeline --> Snapshot
    Snapshot --> Projection[timeline.MessageProjection]
    Projection --> View[MessageList 可见行]
    View --> Markdown[markdown.MarkdownRenderer]
    View --> File[files.SourcePositions]
    File --> Source[files.SourceEditor]
    Session --> Usage[usage.TokenUsage]
    Usage --> Store[(usage.UsageStore)]
    Service -->|窗口可见性| Engine
```

[NativeEngine](../android/app/src/main/java/com/ai/codex/nativechat/NativeEngine.java) 持有本地 CLI 进程。标准输入、输出和诊断使用不同线程。输入队列有容量上限，诊断输出不进入会话。命令输出、账号请求和 SQLite 扫描分别有自己的执行路径。后台工作完成后回到串行队列修改会话状态。

[ChatWorkspace](../android/app/src/main/java/com/ai/codex/nativechat/ChatWorkspace.java) 负责选择会话、停放后台任务和分发 RPC。每个 [ChatSession](../android/app/src/main/java/com/ai/codex/nativechat/ChatSession.java) 只管理自己的对话。切换会话会递增选择版本，旧窗口迟到的操作不会落到新的会话。切换供应商时，连接版本作废，原连接的计时器和文件观察器一并释放。

## 在哪里改代码

源码目录从 [com/ai/codex](../android/app/src/main/java/com/ai/codex) 开始。下表列出原生入口的主要职责和对应检查。

| 路径 | 职责 | 修改后优先检查 |
| --- | --- | --- |
| `termux` | 从签名包读取运行环境标识，核验安装记录和运行程序。安装时校验清单、压缩包及文件 | `RuntimeIdentityTest`、`tools/termux/verify_apk.py` |
| `nativechat/transport` | 处理本地进程的 UTF-8 帧、通用协议字段和 BPS 事件行 | `NativeTransportTest`、`EventLinesTest` |
| `nativechat/provider` | 管理供应商目录、账号存储、模型选择、BPS 请求和响应转换 | `ChatSessionTest`、本地 CLI 回归 |
| `nativechat/session`、`scheduling` | 计算进度标签、静默核对和下次唤醒时间 | `TurnProgressTest`、`DeadlineAlarmTest` |
| `nativechat/timeline`、`nativechat/collections` | 合并流式事件和分页历史，生成不可变行快照，处理图片和命令组 | `TimelineIncrementalTest`、`StreamingTextTest` |
| `nativechat/markdown` | 生成完成消息的文本和样式，链接点击和选择手势交给 `ChatMarkdown` | `MarkdownRendererTest`、ART 输出对照 |
| `nativechat/files`、`picker` | 解析附件和文件位置，读取只读源码，按系统语言排列目录 | `SourcePositionsTest`、`PickerOrderTest`、`DocumentImportTest` |
| `nativechat/usage` | 区分累计计数与单轮增量，解析历史日志，分批提交数据库事务 | `UsageImportTest` |
| `nativechat/skydive`、`phone` | 负责实时传输、屏幕状态核对、手势和权限生命周期 | `FrameLumaTest`、`PhoneTaskDeadlineTest` |
| `nativechat` 中的界面与适配器 | 把用户操作交给服务，并渲染已发布的状态。`WorkbenchPanels` 在打开标签时创建页面 | `NativeChatUiTest`、[真机验收](native-chat.md#真机验收) |

### 消息更新的边界

- 引擎独占原始消息和流式缓冲区。`VersionedList` 用不可变页保存已完成的内容，最后一行单独存放。每个快照都能独立读取，更新不会串起历次快照。
- 流式回复只更新末行时，只有同一不可变前缀才能走局部更新。分页、较早的消息被修改、命令标题变化、图片合并或会话重置时会重新投影。
- 折叠命令收到输出时更新可复制的内容，无需重画标题。重新展开仍能获取最新输出。活动回到前台时主动请求最新状态。
- [ThreadHistory](../android/app/src/main/java/com/ai/codex/nativechat/ThreadHistory.java) 保存会话顺序和索引。只改标题时替换所在页。批量删除仍逐条等待 CLI 确认，被确认删除的 ID 立即从索引移除，下一次发布再整理显示顺序。

- `StreamingText` 的写入端只追加内容。快照持有数组和固定长度，已发布的字符不可修改。相同写入端产生的快照可直接验证前缀，切换会话或替换消息后必须重新核对内容。复制、展开和完成时才按需生成全文。
- `MarkdownRenderer` 遇到普通文字时复用输入字符串。含排版标记或网址的内容仍检查代码围栏、链接目标和 URL 格式。`ChatMarkdown` 处理点击、长按和文本选择。

### 工作台文件查看

`ViewerSource` 使用附件授权读取文件，保留 4 MiB、行数和行宽限制。`SourcePositions` 在规范化换行后计算行号，按需建立行首索引。带行号的改动优先匹配原位置，发生移动时在命中列表里查找最近位置。距离相同或未编号的片段重复出现时不猜测位置。`FragmentSearch` 在长文件里合并多段字面量搜索，发生哈希碰撞时逐字验证。所有匹配状态随本次读取结束而释放。

`ViewerSyntax` 在后台读取 Sora 文档行，终端输出可直接指定同一个字符串的起止位置。主线程只给 `SourceEditor` 设置一次语法样式。跳转时只更新 `LineRange`，绘制可见行时根据范围决定行背景和行号栏背景。

### Skydive 的输入和画面

1. `SkydiveCommands` 在主线程按收到顺序处理命令。`StrokeBatch` 区分完整路径与待续笔画。只有同一代、同一窗口且尚未被工作线程取走的连续部分可以合并。合并保留原始命令 ID 和时效检查。
2. `SkydiveDevice` 在串行输入线程上执行授权、窗口复核与分发。`StrokeCursor` 将坐标和续笔状态绑定到窗口，撤销时清除其有效性。`StrokePath` 在视频坐标系内简化路径，`MotionPacing` 依据物理距离和单调时钟安排 Root 移动事件。
3. `FrameCadence` 仅记录时间和窗口代号。补帧通过 WebRTC 纹理线程请求，不保存像素。`FrameReceipt` 在主线程追踪当前窗口和起始帧计数。只有窗口、采集代号、发送统计和视频尺寸均符合要求时才向输入线程发布可操作的窗口代号。

[动作回放及测量边界](performance/1.0.0.54/README.md)

### 调度与功耗

- `DeadlineAlarm` 由其串行队列持有。没有待办时撤销回调。RPC、权限变更、停止请求、任务静默核对和前台进度文字分别提供截止时间，取其中最早的一个。
- 后台仍处理每条事件，审批、失败、重试和完成继续进入服务状态。隐藏会话的普通文本增量、工具输出和用量事件继续计入当前会话，默认不触发界面发布。重试状态清除、待确认操作和任务结束仍通知服务。等待用户确认时保留原有审批语义。
- 手机操控依据任务到期、状态订阅和无障碍连接变化安排检查。断开连接且已有恢复权限时保留快速检查。缺少自动恢复权限时，额外保留每 30 秒一次的外部授权检查。暂停传输时取消 WebRTC 统计，锁屏和权限核对继续运行。
- 黑屏探测优先对纹理做小尺寸亮度采样，疑似黑屏时再检查原图。仅探测路径使用缩小图像，视频编码尺寸和坐标换算仍基于用户选择的采集尺寸。

### 安装与数据

`generateRuntimeIdentity` 从完整的 `termux-runtime/manifest.json` 生成签名包内的 `identity.json`。普通启动比对安装记录、完整清单的预期摘要、目录和必需程序。解包前再按长度和 SHA-256 检查整份清单。原有安装记录、凭据目录和用量数据库格式均保留。

历史用量导入先检查文件属性，读取期间不持有写事务。每批最多 32 条记录和完成标记。文件还在追加、被截断或数据库写入失败时，后续扫描仍可重试。日志只提取统计和时间字段。

[本次性能数据](performance/1.0.0.52/README.md) · [复现实验](../tools/performance/README.md) · [构建指南](build.md)

## 兼容桌面环境

以下说明适用于保留桌面环境的旧安装和包含桌面载荷的构建。原生入口与桌面入口通过应用私有文件锁串行使用同一套配置。上游应用有独立的 UID 和目录。桌面使用 X11 显示号 `:3`、音频端口 14713–14715 和本机 HTTP 兼容端口 3091。

Debian 负责 Linux ARM64 桌面、X11、图形、输入法和钥匙串。选项目目录和混选聊天引用时，Electron 请求 Android 原生选择器返回原路径；其他文件对话框沿用上游行为。项目命令交给 Termux CLI 的 `app-server`，由它处理工具协议、进程和审批。「视图 → 打开终端」的本地终端另连 Termux Bash 的真实 PTY，共用应用 UID、项目目录和工具前缀。

Termux 后端是 Termux 社区发行版，并非未经修改的 OpenAI 官方二进制。本项目从锁定的 Termux 包获取 CLI 和依赖，只迁移包中的安装前缀，不添加 CLI 逻辑补丁。包清单及下载 SHA-256 在 [packages.lock.json](../runtime/termux/packages.lock.json)。

桌面仍使用指纹限定的 ASAR 适配，包括 Android 窗口、输入和已知客户端兼容修复。原始 ASAR 保留，未知版本会拒绝自动套用；不能把适配后的前端称为“完全原版”。

1.0.0.3 增加小型动态链接兼容库 `libcodex-termux.so`。Android linker 启动私有 ELF 时，真实 `/proc/self/exe` 指向 linker；兼容库只在该情形返回当前 Termux 程序路径，使上游 CLI 能找到同目录 helper。它为 `posix_spawn` 和 `exec` 补齐私有 ELF 与脚本解释器的 linker 启动，保留原始文件动作、进程属性及退出码。Rust 启动 MCP 前会清空环境；兼容库在加载时保存本进程的运行时 loader 路径，供该情形使用，并只向对应子进程补回必要变量。它不解析工具协议或审批。源码见 [linker_compat.c](../tools/termux/linker_compat.c)。

Termux 模式不再自动注册桌面附带的 GNU `node_repl` MCP。迁移只清理指向该内置二进制的旧注册，保留用户自定义的同名 MCP；CLI 自身能力仍由所安装的 Termux 版本决定。

## 目录和升级

主用户的 Termux 根为应用私有目录 `/data/data/com.ai.ncode/env`，程序位于 `env/usr`。原包前缀 `/data/data/com.termux/files` 与目标前缀长度一致，因此替换不会移动 ELF 内部偏移。多用户安装按实际应用目录计算前缀；这些路径不是对其他应用开放的共享目录。

现有 `files/debian/home/<用户>/.codex` 继续作为 `CODEX_HOME`。宿主传入稳定的物理路径，并将应用文件目录绑定到 Debian，使前后端看到相同配置和项目。不会自动删除旧环境、账号、项目或对话。DocumentsProvider 的逻辑 `.codex` 授权入口继续保留。

安装收据 `files/termux-runtime-installed.json` 记录包清单、源资源与目标前缀。资源版本变化会重新安装内嵌程序；用户配置目录位于程序树外。APT 扩展包先通过上游认证，再用安装前缀钩子重定位；相关记录保存在 Termux 的 `usr/var/log/codex-package-relocations.jsonl`。

## 中继与生命周期

[cli_bridge.py](../tools/termux/cli_bridge.py) 在 Debian 内提供 `codex-termux` 入口。它通过抽象 Unix socket 连接 Android 宿主。宿主验证同 UID 对端及本次启动 token，只启动内嵌 CLI，以有界二进制帧转发标准输入、输出、错误和退出码。它不解析或修改 Codex 工具请求，也不替换审批结果。

Root/Shizuku/ADB 是另行授权的 Android 设备能力，不是项目命令运行时的 UID。Termux CLI 按其 Android 发行版能力处理沙箱；不能把 Android 应用 UID 隔离等同于 Linux Landlock。

桌面的工作目录、临时目录 socket 和资源路径在跨越中继时转换为 Android 可见的物理路径。已授予所有文件访问权限时，Git 仅通过该运行时进程的环境配置，信任规范化后的 `codex/Projects` 根及其子目录；不会写入用户全局 Git 配置，也不使用全盘通配信任。

清理删除了旧 Python 执行器、Rust 补丁、专用执行 JNI、相关探针和构建入口。PRoot、X11、安装恢复、手机操控、图形和输入法仍有实际用途。

[构建](build.md) · [验证范围](compatibility.md) · [版本规则](../version.properties)

实测边界：Termux CLI 0.174.0 在该 Android 测试机的 `command/exec` 接口中接受 `readOnly`/`workspaceWrite`，但仍可写入应用 UID 可访问的其他路径。这些策略名称不能作为文件隔离已生效的证明；审批模式与此不同，仍须单独验收。
