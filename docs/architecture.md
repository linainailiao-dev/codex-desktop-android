# 运行架构

从 1.0.0.1 开始，一个 APK 包含 Android 宿主、内嵌 Termux 命令环境，以及运行桌面前端的 Debian 环境。

```mermaid
flowchart LR
    A[Android 界面与生命周期] --> B[PRoot / Debian / Electron 桌面]
    B --> C[stdio 中继]
    C --> D[Android 同 UID 的 Termux CLI]
    A --> N[Android 原生聊天]
    N -->|app-server stdio| D
    D --> E[Termux Bash、Node、Python、Git]
    D --> F[Android MCP / 手机操控]
```

## 前端与后端

「Codex Native」的安装 ID 为 `com.ai.ncode`，宿主类和 JNI 命名空间保留 `com.ai.codex`。普通点击打开桌面，长按快捷方式打开[原生聊天](native-chat.md)。这两个前端通过应用私有文件锁串行使用同一套配置。原版应用有自己的 UID 和目录。新版使用 X11 显示号 `:3`、音频端口 14713–14715 和本机 HTTP 兼容端口 3091。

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
