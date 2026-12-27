# 在 Android 上对照 1.0.0.52、1.0.0.53 和局部 Kotlin 实现

在 Android 用户态运行 ART。实验完全使用生成的数据，读取同一版 Sora 库，不连接模型、读取真实会话或启动 Activity。运行时应先暂停构建与下载。为减少其他进程的影响，两个程序默认固定在可用逻辑核 3，可以通过 --cpu 统一指定其他核。

## 依赖与运行

使用 JDK 21、Python 3、taskset 和内嵌 Termux 的 dalvikvm。Android 私有目录须可写，并且能执行工具链。环境变量使用以下含义。

| 变量 | 内容 |
| --- | --- |
| PREFIX、TMPDIR | 现有 Termux 前缀和应用私有临时目录 |
| sdk | API 37 的 android.jar |
| d8 | Android Build Tools 36.0.0 的 lib/d8.jar |
| sora | 项目所用 editor 0.24.4 AAR 内的 classes.jar |
| standard | Kotlin 2.2.10 的 kotlin-stdlib JAR |
| compiler | Kotlin 2.2.10 编译器的完整 classpath，含编译器依赖 |
| OLD、CURRENT | 含 android/app/src/main/java 的两份源码根目录，依次为 1.0.0.52 和 1.0.0.53 |

在本目录运行。将结果写到新的私有目录。

    experiment="$(mktemp -d "$TMPDIR/codex-art-XXXXXX")"
    python3 -B run.py --old "$OLD" --current "$CURRENT" \
        --work "$experiment/work" --out "$experiment/art.csv"
    python3 -B paired.py --work "$experiment/work" --out "$experiment/paired.csv"
    python3 -B report.py "$experiment"

每次改动生产源码后重新编译。仅在复测同一批 DEX 文件时才使用 --skip-build。使用 --rounds 0 可只编译并核对输出。旧版的消息追加规则从 1.0.0.52 的 MessageList、ShellPanel 对应路径移入 Variant.java.in，适配器直接提取该版 ViewerSource 和 FilePanel 中的位置与样式计算。Markdown 旧实现仅替换了链接回调与颜色注入。新版直接调用项目类。共同工作量之外的 URI 授权、文件解码、编辑器布局与 Canvas 绘制均排除在计时区间外。

## 如何阅读结果

- 主对照运行三个版本的全部六种排列，每项预热 10 批、记录 11 批。每行保存整批的墙钟时间、测试线程 CPU 时间、ART 进程分配量增量和批次数。先将整批数值除以 repeat，再汇总。每轮先取中位数，再取六轮的中位数。
- 聊天计入分片合并、快照发布、命令折叠或展开、可见文字追加和一次读取全文。单元测试另外验证了快照的历史内容和跳帧后的显示。用 StringBuilder 接收可见字符，Android 输入框布局和屏幕绘制不在该指标内。
- 后台任务回放包含 64 条命令，每条对应开始、输出、两次相同用量和结束事件。最后追加一次整轮完成。合成时间每次推进 50 毫秒。发布请求数反映引擎的返回信号，不能换算成真实屏幕帧数、系统唤醒或电池用量。
- 样式准备测量构造行背景数据并核对 40 个可见行。旧版直接按下标查询连续列表，省略实际框架内的额外查找。新版将此微小操作每批重复 4,096 次，降低计时器误差。两者均按一次准备折算。这个局部倍率不能当作整个查看器的提速。
- ART 的分配统计包含进程内其他线程，具有分配块粒度。小量分配在某批可能记录为 0，不代表完全没有分配。分配字节数也不代表常驻内存。用量变化以 CPU 时间与分配量为代理指标，未测毫安时。
- Kotlin 组只替换 StreamingText 和 EventLines，其他 Java 调用方与测试数据一致。Paired.java 在同一进程分别加载两套 DEX，交替先后顺序。第二次运行反转加载与场景顺序。每个场景每次预热 12 对、记录 30 对。报告使用 60 对相邻样本的 CPU 时间比值中位数。Kotlin 对照源码只存在于本工具目录。
- Equivalence.java 在计时外核对生成文字、链接目标、样式范围、语法颜色、文件位置和 UTF-8 分片的 SHA-256 摘要。应用不依赖实验程序或输出数据。
