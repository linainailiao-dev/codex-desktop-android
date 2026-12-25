# 回归验证

在 Linux/WSL 的 Linux 文件系统执行：

```bash
python3 -B tools/ci/check-source-integrity.py
python3 -B tools/ci/run-host-tests.py
```

主机测试需要 Python 3.12 及以上、Node.js，输入法测试需要 `websockets`。各套件在独立进程运行，覆盖钥匙串、输入法、折叠屏、安装事务、桌面 ASAR 适配、MCP 配置、Termux 前缀迁移、stdio 中继和 Release 组件/发布保护。部分安装宿主测试还需要 `sudo` 和特定系统工具；跳过项应按实际输出记录。

Android 单元测试使用构建指南中的原生输入：

```bash
gradle -p android -PcodexRuntimeJni=/absolute/native/runtime   -PcodexX11Jni=/absolute/native/x11   -PcodexTermuxAssets=/absolute/termux-assets :app:testDebugUnitTest
```

原生聊天的 JVM 测试包含在上面的任务里。要额外运行 Android 控件、侧边栏、设置、系统文件选择器、输入法区域和生命周期测试，在相同构建参数下加上 `-PcodexNativeChatUiTests=true --tests 'com.ai.codex.nativechat.*' --tests 'com.ai.codex.picker.*'`。该选项仅为测试引入 Robolectric，首次运行需要下载相应的 Android 运行库。

还可以用 JDK 17、Python 3 和本地 CLI 做独立联调。下面的探针在临时目录内设置 `HOME` 和 `CODEX_HOME`，以本机回环地址提供模拟的 Responses 服务，检查项目创建与重命名、配置读写、中文流式输出、历史续聊、中断、拒绝命令和单次批准写入临时文件。它检查模型请求中是否同时保留环境提示、用户指令与指定的思考强度。单独的临时目录只使用随机生成的无效测试密钥，验证 CLI 保存、重启与登出。真实浏览器授权、API 可用性和账单不在此测试范围内。

```bash
python3 -B tools/termux/native-chat/probe.py --cli "$(command -v codex)" --json /absolute/json-20260719.jar
```

探针还检查只读新对话、恢复对话后依次切换四种权限、切换前后用户配置文件一致，以及命令等待批准时更换下轮权限后仍能拒绝当前命令。完全访问只在空闲会话内测试，切回请求批准后才发送下一条消息。自动审核的线上判断不在测试范围内。

Android 上的 `--cli` 应指向 APK 内嵌的原生 Codex 可执行文件。使用[原生聊天验收清单](../docs/native-chat.md#真机验收)补充签名、安装、系统权限和性能验证。

`TrustedHttpsArtifactTest` 使用 JDK 自带本地 HTTPS 服务和测试证书，在单独的 Linux JVM 执行，不能用 Android 编译 API 代替 JDK。它验证下载缓存与 HTTPS 行为，与已删除的旧执行器无关。

```bash
python3 -B tools/install/test-host-https.py --junit /absolute/junit-4.13.2.jar --hamcrest /absolute/hamcrest-core-1.3.jar
```

真机迁移测试应覆盖：冷启动、覆盖升级、账号与旧对话、新任务的中文读写/退出码、PTY 输入与取消、并行任务、切换应用后的恢复、pip/npm/包安装、共享存储项目、Android MCP、输入法、图形和 CC Switch。分别测试“请求批准”“帮我批准”“完全访问”的实际行为，不能用一种模式的成功推断另外两种。

1.0.0.1 的独立应用 UID 探针已验证 Termux CLI 0.174.0、Python/Node/Git/rg、Java 中继、中文文件读写、PTY 中文输入和退出码。它不等于主桌面连接、模型审批、所有 ROM 或首次整包安装已验收。
