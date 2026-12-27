# Changelog

## 1.0.0.54 — Skydive 连续拖动与画面反馈

- 收到完整拖动路径时直接提交。连续收到坐标时按笔画分段，保留每个动作的回执，避免把新的起笔拼入前一笔。
- 按轨迹距离分配移动时间，优先保留转角和折返。短滚动按距离调整时长。Root 触控按刷新率安排采样，减少密集事件追赶造成的停顿。
- 触控期间短时提高视频采集上限，页面停止变化时补取限帧间隔内的最后一次更新。切换窗口后核对新的发送回执，旧页面的确认不能用于新页面。

[Skydive 动作回放与范围说明](docs/performance/1.0.0.54/README.md)

## 1.0.0.53 — 长回复、后台任务与文件查看

- 生成回复或显示终端输出时，直接追加新到达的内容。预览达到上限后，复制和查看全文仍能拿到最新内容。
- 后台任务保留完整输出和 Token 统计，减少重复的状态发布。任务结束、重试恢复和等待确认仍会更新通知。
- 查看文件时，多个改动可以一起定位。来回跳转大段改动时只更新高亮范围，避免逐行创建背景样式。
- 普通文字直接显示。Markdown 解析与链接点击分开处理，源码和终端高亮共用按范围读取的词法分析逻辑。

[同机测试与 Kotlin 对照](docs/performance/1.0.0.53/README.md) · [模块说明](docs/architecture.md)

## 1.0.0.52 — 启动、长会话与后台功耗

- 日常启动只读取运行环境标识。首次安装和更新运行环境时继续校验完整文件清单。
- 长回复只刷新变化的消息。收起的命令组保留最新输出，批量整理历史时减少列表重排。
- 工作台按需创建页面。隐藏终端暂停界面刷新，回到前台后补齐输出。聊天和手机操控按实际任务安排计时。
- 用量历史分批写入。改进大目录排序、BPS 流式读取和连续图片合并。清空文件变更后，原先的审批立即失效。
- [查看分项性能报告](docs/performance/1.0.0.52/README.md)和[运行架构](docs/architecture.md)。

## 1.0.0.51 — 手机操控快速模式与分辨率

- 在「设置 → 手机操控」开启快速模式。标准和快速分别请求 sd-fast 和 sd-ultrafast。选择自动保存，不改变思考强度和普通聊天设置。
- 分辨率压缩提供省流、均衡、高清和原画四档，默认均衡。按屏幕比例采集并调整视频码率，显示采集目标和最近发送的画面尺寸。
- Android 12 及以上已连接时可以调整采集尺寸。切换会清除旧坐标，收到新画面后再操作。Android 11 的选择在下次共享生效。

## 1.0.0.50 — 手机操控思考强度

- 「设置 → 手机操控」的任务输入框下方可以直接选择低、中、高、极高，默认从低调到高。选择自动保存在本机，与普通聊天独立。
- 已开始的共享保留建立连接时的档位。共享中改选会显示下次共享的选择，不会打断操作。若服务端明确返回档位，界面和最近操作会显示该值。

## 1.0.0.49 — 手机输入、桌面搜索与任务续接

- 「允许文字输入」在本机保存，切换会话、关闭共享或重启后沿用。关闭触控时仍然禁止写入。
- 明确指定应用时，优先从前台打开唯一匹配的已安装应用。改进小米桌面搜索框和输入窗口的识别，分别核对窗口归属和受保护页面。
- 短暂断网时先暂停并等待原连接恢复。共享期间可以点「继续当前任务」。最近操作中显示窗口暂停、恢复和结束原因。

## 1.0.0.48 — 连续绘制和打开应用

- 将连续拖动的坐标合成路径，按笔画长度和采样点数分配时间。Root 支持同一窗口内的短间隔续笔，超时后自动抬起。暂停和切换应用会取消待执行的旧动作。
- 对「打开笔记，新建一个笔记」这类明确的文字任务，允许触控时优先匹配已安装的应用。唯一匹配并核对前台后再继续，打开应用不需要向桌面搜索框输入文字。
- 共享中也能调整本次文字输入权限。新增本地「最近操作」记录，显示动作、耗时和结果，不保留内容、触点和屏幕画面。

## 1.0.0.47 — 统一免确认权限

- 在「设置 → 手机操控 → 权限设置」顶部选择「关键步骤先询问」「本任务可免确认」或「始终免确认」。普通手机任务与 Skydive 读取同一项已保存的选择。
- 移除旧页面的重复确认入口。应用名单、后台屏、敏感权限和操作记录保留在「高级设置」。
- 始终免确认仅跳过允许范围内的应用操作询问。系统授权、禁止名单与实时共享保护继续生效。

## 1.0.0.46 — 自动选择操控权限并修复闪退

- 「手机操控 → 权限设置」可查看 Root、无障碍、悬浮窗、屏幕共享、麦克风及通知权限。开始时优先复用或连接 Root，失败时自动使用已连接的无障碍。取消应用内重复确认，保留系统录屏授权。
- 普通触控可以在获准共享后自动执行。输入文字、敏感步骤和要求逐次确认的应用仍然会询问。
- 支持服务端的打开应用指令。仅匹配已安装应用的准确名称或包名，核对前台窗口后才报告成功。
- 采集画面近黑时提示检查录屏冲突或切换应用，暂停发送新的触控指令。不再给控制悬浮条设置防录屏标志。
- 修复 Skydive 在语音共享开始时可能因录音器未初始化而闪退的问题。录音通道在建立连接前配置，暂停和继续沿用同一配置。
- 录音失败时结束本次共享并显示提示。不开启麦克风时仍可使用文字任务。
- 修复在后台查询 Android 工具状态时，首次加载桌面组件可能触发的闪退。
- 识别同一应用的弹窗、控制悬浮条和系统手势边缘，减少误判。暂停视频时显示具体原因，切回允许的应用后自动恢复。

## 1.0.0.45 — 实时看屏与多指触控

- 「设置 → 手机操控」新增 Skydive 会话，支持文字任务、可选麦克风和仅看屏模式。视频通过 Android 共享屏幕和 WebRTC 传输。此 Android 适配为非官方实现，访问权限由 ChatGPT 服务决定。
- 触控优先选取已连接的 Root，否则使用无障碍服务。支持双指缩放及同步多指轨迹，取决于服务端发送的动作和设备支持。
- 悬浮条可暂停、继续、确认操作和停止。系统停止共享、锁屏或操控通道断开时会结束会话。详见[使用说明](docs/native-chat.md#手机操控与-skydive)。

## 1.0.0.44 — 上下文缓存命中率

- 点模型右侧的上下文圆环，可查看最近一次请求和当前会话累计的缓存命中率。两项都按缓存输入 Token 占输入 Token 的比例计算。
- 无法计算时显示「—」，明确没有命中时显示 0%。

## 1.0.0.43 — 输入预测

- Codex 完成回复后，在空输入框中用灰字建议下一句话。按回车填入可编辑草稿，确认后再发送。直接打字或添加附件即可忽略。
- 可在「设置 → 输入预测」开关此功能。每轮最多额外请求一次模型，服务商返回的预测用量计入总量和模型排行。

## 1.0.0.42 — 项目目录和命令高亮

- 「文件」默认打开当前项目目录，支持逐级浏览、刷新和返回原位置。点「会话文件」查看本次会话涉及的代码。
- 识别命令和脚本写入的项目文件，点卡片可直接预览。有明确位置的改动会定位并高亮。
- 展开单条命令后，Shell 面板才会为命令和代码输出着色。面板不显示行号，复制保留原文。

## 1.0.0.41 — 工作台文件预览和网页来源

- 在工作台打开「文件」，查看当前会话的源码或自行选择文件。Sora 只读预览支持语法高亮、行号、搜索、跳转、选中复制、双指缩放和自动换行。
- 点文件变更下方的卡片可定位并标亮对应行。同一文件有多处改动时，点上下箭头切换。点「查看差异」仍可查看当时的修改记录。
- 点 AI 回复、子代理会话和搜索记录中的网页来源可在工作台浏览器查看。多个来源先显示标题和域名，由你选择打开哪一页。

## 1.0.0.40 — 记住 FAST 开关

- 切换会话、重新打开应用或修改上下文后重连，都会恢复该会话的 FAST 选择。手动关闭和点重置也会记住。
- 同一渠道的新对话会沿用上次手动选择的速度。不同账号和渠道分别保存，切换 FAST 不会修改默认模型或思考强度。
- 切到不支持 FAST 的模型时使用标准速度，切回支持的模型时恢复加速偏好。重启后立即发送消息时，会先确认当前模型的加速档位。

## 1.0.0.39 — 悬浮工作台与手势导航

- 工作台从底部滑出，覆盖聊天输入框。半屏和全屏切换时聊天区保持原高度，收起后可在原位置继续编辑草稿。
- 半屏时点面板上方的聊天区域即可收起工作台。终端和浏览器唤起输入法时，聊天区保持原位。
- 工作台背景延伸至屏幕底边。系统手势条下方的颜色跟随当前标签，终端快捷键、浏览器按钮和子代理列表仍在系统导航区域上方。

## 1.0.0.38 — 底部工作台

- 点聊天输入框下的拉手打开半屏工作台，再往上拖可全屏。工作台会给状态栏、摄像头区域、系统导航栏和输入法留出空间。
- 在当前项目使用 Bash 终端，支持多个终端、快捷键和复制输出。收起工作台或切换标签会保留正在运行的命令。
- 子代理列表移至工作台。点子任务的「查看会话」仍可直达对应记录。
- 浏览器支持多标签和本机服务预览。点聊天消息里的本机网址可直接预览。
- 修复切换会话后消息列表可能停留在中间的问题。手动查看早先消息时保留阅读位置。

## 1.0.0.37 — 右侧栏查看子代理会话

- 点聊天页右上角的双人图标，或从屏幕右边缘向左滑，查看当前会话的子代理、模型和运行状态。
- 点子任务上的「查看会话」，在右栏阅读对应的消息和工具记录。涉及多个子代理时，相关会话会优先显示。
- 支持加载更早的消息。关闭右栏后回到原对话，保留草稿和任务进度。

## 1.0.0.36 — 运行中添加模型、保存模型设置和查看子任务

- 模型详情页统一使用「保存设置」。可以保存上下文长度、显示名称和思考强度，不会切换账号、当前模型或渠道默认模型。
- 在当前账号或渠道的模型列表里点「默认模型」，可单独选择默认值。聊天栏的模型选择仍用于当前会话。
- 任务进行时也可以在渠道详情中点「添加模型」。新增模型会出现在列表里，当前任务继续使用原来的模型。BPS 直连可从账号的授权列表中添加。
- 修改当前模型的上下文上限后，空闲时应用会用原模型重新打开当前会话。若还有任务在运行，新长度在新建或重新打开会话时生效。
- 点聊天里的「子任务」可查看状态、模型和记录附带的回复。工具没有返回内容时，点开也会有说明。

## 1.0.0.35 — 侧边栏会话多选

- 点侧边栏顶部的「多选」，或长按一条会话后选择「多选」。可跨项目勾选、按项目选择，批量置顶、取消置顶、复制标题或删除。
- 搜索和加载更多历史时保留之前的选择。点「仅看已选」可集中核对不同项目的会话。
- 批量删除前列出会话标题、目录和时间，排除运行中的任务。只删除确认过的会话，保留项目文件。

## 1.0.0.34 — 直接删除本机账号

- 在「模型与供应商」点账号旁的垃圾桶，或在详情页右上角点「删除」。普通账号、JSON 导入账号、BPS 直连账号和 API 渠道都可以直接删除，无需先切换、退出登录或关闭直连。
- 确认框列出将清理的本机数据。删除当前账号后切回原有账号，删除其他账号时保持当前连接。项目和会话记录保留。

## 1.0.0.33 — JSON 账号的 BPS 直连

- 新导入的登录 JSON 和已有的独立账号都可以开启「BPS 直连」。支持读取本账号可用的模型和思考档位，也可以补充同一账号的 Excel 授权 JSON。
- 手机端直接连接 BPS，支持流式对话、图片附件和本地工具调用。工具由内置 Codex 按现有审批设置处理。
- 普通 Codex 和 BPS 分开记住模型、思考档位与上下文设置。可单独暂停或移除 BPS 授权。到期时提示更新，保留未发送的草稿。
- 原有的 Sub2API 站点连接方式继续保留。站点密钥使用网关兼容模式，直连账号无需填写站点地址。

## 1.0.0.32 — Sub2API、JSON 账号导入与上下文设置

- 在「模型与供应商」添加 Sub2API 站点。可获取模型列表、读取 Codex 模型目录，或从本机 JSON 选择模型。可按渠道开启 BPS 兼容模式，实际路由由站点控制。
- 聊天圆环和侧栏可查看站点提供的余额、密钥限额、订阅额度与重置时间。「用量统计」单独列出当前密钥的用量和实际费用。
- 从文件或剪贴板添加 JSON 账号。支持从多个账号中选择，导入后可先检查名称和地址，再保存并切换。
- ChatGPT 账号和 API 渠道都可按模型设置上下文长度。支持 `200K`、`1M`、`1.5M` 和整数，输入时显示完整 Token 数。

## 1.0.0.31 — 用量、插件和聊天界面

- 设置列表增加线条图标，短选项的当前值靠右显示。窄屏和大字号下保留分行布局。
- 用量页把总量、趋势和输入输出明细放在一起。模型排行按同一比例展示用量条，点模型可查看同一时段的独立曲线。
- 插件页增加状态标签、分类筛选和空列表操作。详情页先介绍功能，再列出开发者、版本和插件来源。
- 点模型右侧圆环，从底部查看上下文详情、剩余额度与重置时间。上下文和账号使用不同的图形区分。
- 每轮任务的 Token 和耗时紧跟回复显示。空间不足时，模型名称和思考强度分行排列。

## 1.0.0.30 — 插件与用量统计

- 在「设置 → 插件」查看已安装的插件和插件市场，按名称、分类或开发者搜索，查看功能并确认安装或卸载。
- 「设置 → 用量统计」新增可滑动的 Token 折线图、输入与输出明细和模型用量排行，支持近 7 天、30 天、90 天及全部记录。
- 每个任务结束时，在对话末尾显示本轮消耗的 Token 和执行时间。重新打开会话后，可以查看本机保留的历史用量。
- 模型选择右侧的圆环显示最近一次请求的上下文占比。点按可查看上下文余量和当前账号提供的剩余额度。

## 1.0.0.29 — 统一模型与供应商界面

- 「模型与供应商」沿用设置页的标题栏、分组和独立圆角列表行。当前渠道直接标注「当前」，右上角可刷新账号和模型。
- 登录、编辑渠道和模型详情沿用相同的浅色与深色主题。思考强度和常用上下文长度通过单选框设置。
- 「获取模型」打开全屏选择页，支持搜索和跨搜索结果多选。已添加的模型会单独标记。

## 1.0.0.28 — 原生完整版

- 发布签名 Release APK，关闭应用调试。新安装可以直接初始化内置 Termux 和 Codex CLI，使用原生聊天、项目、附件和手机工具。
- 原生版可独立初始化账号目录。已有桌面环境的安装继续使用原目录，保持原包名和签名。
- 下载页仅保留约 264 MiB 的原生完整版 APK，首次安装和覆盖升级均使用这一份。安装包不含桌面客户端和 Linux 镜像。

## 1.0.0.27 — 聊天链接与图片预览

- 对话里的 Markdown 网页链接显示为可点击的标题，支持加粗链接和直接粘贴的 HTTP、HTTPS 网址。代码示例保留为文本。
- 输入框和已发送消息中的图片附件显示缩略图。点开后可双击或双指缩放、拖动查看细节，同组图片可前后切换。长按图片附件仍可选择外部应用。

## 1.0.0.26 — 返回上次打开的会话

- 重新启动原生端时自动打开上次选中的会话。即使会话已排到历史列表第二页或更早，也会按编号找回。
- 后台任务完成不会切走当前会话。主动新建空白对话或删除当前会话后，下次启动进入新对话页。

## 1.0.0.25 — 记住模型选择，允许截图

- 聊天框选择的模型和思考强度按渠道、会话保存在手机上。新会话沿用当前渠道最近一次选择，原会话优先恢复自己的设置。
- 模型页区分当前会话使用的模型和渠道默认模型。
- 登录、渠道编辑和应用内授权弹窗允许截图。密钥仍默认遮挡。

## 1.0.0.24 — 独立模型页

- 点侧边栏账号或「更多 → 模型与供应商」，按订阅、官方 API、自定义三组管理渠道。点进详情再登录或选择模型，查看其他渠道不会自动切换。
- 编辑渠道时可读取模型列表，按名称或 ID 搜索、多选、全选，也可以手动添加模型。支持加密保存可选请求头。
- 自定义模型可设置显示名、上下文长度和思考选项。选择模型并设为默认后，后台服务会完成切换。
- 原有项目、会话和 1.0.0.23 的渠道配置可继续使用。

## 1.0.0.23 — 供应商列表和会话切换

- 侧边栏在原项目或置顶位置高亮运行中的会话，折叠项目也可看到提示。
- 支持多个 ChatGPT 登录和 Responses API 供应商。各自设置模型，所有账号共用项目和会话。
- 运行中调整模型、思考强度或 FAST，后端确认后从下一次模型请求生效。切换权限时先中断任务，确认新权限后在原会话自动发送一次「继续」。
- 从后台返回时保留文字和附件，收起输入法。

## 1.0.0.22 — 文件附件和多会话

- 从回形针选择文件后，输入框显示可移除的附件卡片。消息中的本地文件链接也会显示为附件。轻点用系统默认应用打开，长按查看或复制路径。
- 任务执行时可以新建对话、切换项目或打开历史会话。侧边栏集中显示运行中的任务、待确认的请求和最近的后台结果。
- 每个已建立的会话分别保留消息、草稿、附件和审批。停止键只停止当前任务，安全退出会结束所有任务。

## 1.0.0.21 — 侧边栏加号和附件选择修复

- 侧边栏的加号紧挨「添加项目」，右半行仍可点击。
- 兼容「安全访问」等系统选择器返回的已授权文件链接。无法直接访问原路径时，将所选文件导入应用内副本。

## 1.0.0.20 — 侧边栏会话管理和剩余额度

- 分开项目标题和会话的选中样式，调整间距与缩进。置顶区、项目和历史对话按会话编号去重。
- 长按会话可以置顶、取消置顶、创建分支、重命名、复制标题和确认删除。置顶顺序保存在原生端，其余会话变更通过 Codex 后端执行。
- 登录后可在侧边栏和账号设置查看剩余额度，按后端返回的周期显示重置时间、剩余比例和积分余额。

## 1.0.0.19 — 模型浮层和思考强度滑条

- 模型、思考强度与 FAST 合并到发送键旁的入口。在同一浮层里查看模型列表、拖动滑条和切换闪电开关。
- 使用 Codex 返回的实际思考档位。支持时显示 Ultra 和「∞ 持续」。右上角可恢复当前模型默认强度和标准速度。
- 移除「询问进度」提示条、确认框以及对应的消息发送逻辑。保留手动插话、任务状态、重连提示和历史回复恢复。

## 1.0.0.18 — 命令展开、看图记录和 FAST

- 点击终端摘要展开命令列表，再点任意命令，在原位滚动查看 Shell 输出和执行结果。
- Codex 查看本地图片时，对话显示文件名和缩略图。连续查看可成组浏览，长按缩略图可复制路径。
- 长按消息或终端文字可选择、复制和引用。点回复上方的 Codex 打开全文操作菜单。
- 输入框上方增加 FAST 按钮，按后端返回的模型能力启用，切换速度不改变思考强度。

## 1.0.0.17 — 默认打开原生聊天

- 普通图标打开原生 Codex。长按可打开桌面版，两个界面之间可以安全切换。
- 任务运行时可向同一轮插话。长时间没有文字回复时可询问进度，并查看本地连接查询耗时。
- 连续命令合并为动作摘要，支持在聊天中展开和收起各条命令与输出。失败项显示退出码。
- 原生对话支持本地图片预览和多图浏览。保留原包名与签名。

## 1.0.0.16 — 任务进度和独立的思考强度选择

- 原生输入框下方的模型和思考强度可以单独选择。任务执行中可以提前选下一轮的模型和强度。
- 顶部显示当前工具或任务阶段及耗时。Android 断网、网络恢复、Codex 重试和重连分别提示。
- 如果长时间没有新进度，向本地 Codex 核对任务状态。确认同一轮任务已结束后从历史补回结果。不会自动重发消息。
- 减少生成长文件时传输的重复内容，长回复超过预览上限后避免反复刷新相同文字。

## 1.0.0.15 — 对话内切换权限

- 原生输入框下方新增权限按钮，可以选择「请求批准」「帮我批准」「只读」或「完全访问」。启用「完全访问」需再次确认。
- 选择仅作用于当前对话。任务执行中可以提前选择下一轮权限，也可取消切换。已发出的审批请求仍由你单独处理。
- 切换时等待后端确认。管理策略禁用的模式会变灰，切换对话或权限后旧菜单自动关闭。
- 已初始化的 Codex Native 1.0.0.12 至 1.0.0.14 可用 `hotfix` 覆盖升级。首次安装请使用 `full`。

## 1.0.0.14 — 原生项目、账号与 Android 系统选取

- 侧边栏展示 Codex 项目和历史对话。支持选择目录、新建空白项目、重命名、搜索和分页续聊。
- 支持使用 ChatGPT 浏览器授权、设备码或 OpenAI API Key 登录，切换已配置的服务商和退出登录。
- 新增系统提示词、模型与思考强度、思考摘要、回复详细程度、联网搜索和命令审批设置。保留当前对话单独选择模型和强度的入口。
- 原生聊天及桌面版改用系统文件和目录选择器。支持文件多选、直接引用可访问的本地路径和导入云端副本。应用私有目录仍可从原生端的「应用内」选项进入。
- 继续使用 `com.ai.ncode` 的签名。已初始化的 1.0.0.12 或 1.0.0.13 可以用 `hotfix` 覆盖安装，首次安装请使用 `full`。

## 1.0.0.13 — Codex Native 桌面启动修复

- 修复桌面初始化误拒绝 `com.ai.ncode` 项目目录、在窗口打开前以代码 1 退出的问题。保留对目录边界和符号链接的检查。
- 新版和原版使用不同的桌面调试端口。系统文件选择器和无障碍设置会显示 Codex Native 名称。
- 在窗口打开前退出时，「查看诊断」会显示经过脱敏的最后几行运行日志。
- `hotfix` 适用于已完成运行环境初始化的 Codex Native 1.0.0.12。首次安装或清除过应用数据时请使用 `full`。两种包均保留默认桌面入口与「原生 Codex」快捷方式。

## 1.0.0.12 — Android 侧栏补丁

- 首页与本地聊天中，常驻窄导航条和固定图标栏按原版布局占位，避免遮住左侧标题和输入框。可完全收起的主侧栏保留覆盖式优化。
- 包含 1.0.0.11 的 300 秒启动等待调整。需在已初始化的 1.0.0.10 完整版或基于它的 1.0.0.11 补丁上覆盖安装。

## 1.0.0.11 — Android 启动补丁

- 桌面窗口启动等待上限从 90 秒调整为 300 秒。窗口就绪后立即进入，超时前复查就绪信号。
- 小补丁需覆盖安装在已完成运行环境初始化的 1.0.0.10 完整版上。

## 1.0.0.10 — Android 完整包

- 修复新版桌面端解析运行环境时漏识别内置 Termux 的问题，避免向本地会话注入依赖 Debian 可执行文件的 `node_repl` 和 `artifact_session`。
- 启动时清理指向应用内桌面版 REPL 的旧注册，保留使用其他路径或远程地址的自定义 MCP。

## 1.0.0.9 — Android 完整包

- 新增经典加速，保留 Zink / Turnip 硬件探测，跳过 Termux:VA 及其 Electron 参数。默认仍为自动，经典模式探测失败时需手动切换兼容模式。
- 因当前 X11 环境无法正确合成透明伙伴窗口，在 Android 端隐藏上游共享的迷你界面与智能伙伴设置入口，禁用伙伴恢复及快捷键。保留用户原有配置文件。
- 桌面端更新到 26.1209.41427，内置 Termux Codex CLI 更新到 0.177.3。对已识别的 1.0.0.4 至 1.0.0.8 运行环境沿用 CLI 增量更新逻辑。

## 1.0.0.8 — 侧栏修复包

- 仅在首页和本地会话使用覆盖式主导航。设置、插件、上下文导航和未知页面沿用原版布局。切换布局时更新 React 缓存。
- 支持从 1.0.0.7 的旧侧栏补丁升级。小包仅供已完成初始化、运行环境完整的 1.0.0.7 覆盖安装，不能用于首次安装或清空数据后恢复。
- 构建时使用 `--hotfix-base` 指向原完整 APK，并提供相同的镜像、桌面和 Termux 输入。校验工具会对照原包检查运行环境清单并确认未携带三个大型安装档案。

## 1.0.0.7 — Android 图形与侧栏测试包

- 在已验证的 KGSL 设备上使用 Zink + VA 图形路径，保留视频硬解和软件兼容模式。修复 Zink 与 VA 共用进程时错误请求 DRM/KMS 句柄的问题。
- Android 导航侧栏采用覆盖式布局，保持正文宽度，减少开合时的大范围样式重算和正文重排。
- 沿用 1.0.0.6 的桌面 26.1209.22210、Termux CLI 0.177.1 和原签名 debug 构建。

## 1.0.0.6 — Android 测试包

- 桌面更新到 26.1209.22210，内置 Termux CLI 更新到 0.177.1。从 1.0.0.4 或 1.0.0.5 的标准环境升级时，仅更新两个 Codex 程序、包重定位脚本和 dpkg 中的 Codex 记录。
- 重复展开同一侧边栏时复用已有列表，减少重建和布局开销。收起后隐藏列表并禁用触摸和焦点。

- 为新建、恢复、分叉会话及子任务补充内置 Termux 环境说明，保留原有指令和其他应用上下文。
- 修复包重定位输出 PAX 扩展头导致依赖安装失败的问题，使用支持长路径和长链接的 GNU tar 格式。
- 增加实际原生 CLI 请求传递与软件包归档回归验证。

## 1.0.0.5 — Android 测试包

- 更新桌面到 26.1204.51411，Termux CLI 到 0.175.0。覆盖 1.0.0.4 时保留其他已装 Termux 包和本机配置。
- 创建项目和聊天混选引用使用支持书签、排序、过滤、缩略图与图片/视频预览的 Android 浮窗。内置 Termux 书签打开实际目录。
- 本地集成终端进入 Termux Bash。支持视频硬解的设备通过 AVC 探测后启用 Termux:VA，SM8750 使用 Demo 验证过的直接帧导入路径。
- 省略 Debian 的两份二进制 APT 缓存、软件源索引和包描述；原镜像中共 11 个文件，189,449,208 字节。升级只回收仍与旧镜像一致的文件；需要时可在 Debian 中运行 `apt update` 重建索引。
- 文件读取与导出、交互、前台剪贴板三个应用内开关默认启用。保留用户已保存的选择和系统授权要求。

## Unreleased — Codex desktop and engine update

- Update the Linux ARM64 desktop to 26.1123.91003 and the matched GNU engine pair to 0.173.0.
- Support the desktop's separate webview.asar with fingerprinted admission, independent backups and recoverable paired adaptation.

## Unreleased — Automatic folding display layout

- Detect folding hardware through Android hinge capabilities and Jetpack folding features, retaining positive detection for the cover screen across restarts.
- Adapt native file pickers to current display dimensions and safe edges, enable the keyboard resize default once on detected folding devices, and remember sidebar choices for compact and expanded windows.
- Incorporate the file-picker contribution from JasonZheng888 in PR #12 into the application launch path. Layout selection follows device capabilities across app versions.
- Declare Android 17 local network access and expose its system permission request in Android tools.
- Use 22 CSS px for conversation and Dot messages on the Xiaomi 18 Fold inner display, and 18 CSS px for menus, project and conversation lists, titles, and composers. The outer display uses the default text size.
- Let Xiaomi 18 Fold users tap an existing gray suggestion to fill an editable draft on either display. The user reviews or edits the draft and presses Send.

## 2026-11-27 — Probe PRoot seccomp acceleration before use

- Select acceleration using a bounded, side-effect-free nested-exec probe under the actual Android app or Python tool entrypoint. A passing probe must also observe PRoot's acceleration banner.
- Validate the compatible path before disabling acceleration. If both probes fail, stop before running the installer or user command; never retry user work automatically.
- Cache results separately for Java and Python callers, keyed by system and native runtime identity. Reprobe after ROM, kernel, APK native library or rootfs changes.
- Include the policy module in APK assets and load it by its installed path with Python isolation enabled. Preserve the managed GNU executor's existing fixed syscall-translation policy.
- Add JVM and Linux Python regressions for selection, cache invalidation, bounded cleanup and isolated tool startup. Android device validation remains pending.

## 2026-11-15 — IME stability and desktop high refresh

- Keep a retained editor open through transient Electron visibility/context changes; validate passive hide requests using focus metadata and reject stale replies after a newer user gesture. Outside taps and native Activity pause still dismiss normally.
- Clear the X11 surface's self-locking current-rate vote. While the desktop Activity is resumed, prefer the fastest mode at the same physical resolution and release the preference on pause. X11 continues following the actual selected display mode.
- Add transient-context, user-intent race and resolution-preserving refresh selection regressions.
- Bundle and refresh both guest IME files during existing-container startup, so APK updates also deploy the bridge fix.

## 2026-11-15 — Live work detection and continuous glow

- Use the launcher's transparent mark for every notification; remove action-dependent system icons and the obsolete two-bar mark.
- Recognize suffixed rollout filenames while retaining the canonical thread ID. Handle current `response_item` tool calls and `item_completed` events so ordinary checkout/build work is observed too.
- Replace the five outline bands with a continuous GPU falloff and spatial dithering on Android 13+, retaining the 50 dp stroke and 900 ms cycle. Older Android uses a finer 64-layer fallback.
- Follow display mode refresh changes in the X11 surface without requiring a resize. Request Android's high-refresh scheduling category while visible, clear it on pause, and remove the old beam's fixed frame throttle.

## 2026-11-14 — Phone effects and readable live actions

- Restore the original screen-edge glow through the current overlay lifecycle, with twice the stroke widths and a 900 ms rotation period (previously 9 seconds).
- Use the overlay's action text in the phone live card, with current app, recent steps, pause/continue and task-bound stop controls.
- Prefer phone activity over the general Codex live notification across the separate runtime process; restore general work status when the phone task ends.
- Show complete compact action phrases and full expanded details instead of sliding five-character fragments. Use action-specific notification icons where supported by the system.
- Keep the ColorOS presentation on the standard Android Live Updates path; the separate OML service template is not embedded in this native app.

## 2026-11-14 — Workstation handoff and live status source update

- Target Linux ARM64 desktop `26.1111.21308` and GNU Codex `0.169.0`; preserve the prior device qualification as a separate baseline.
- Update the vendored native dsh-Go driver and adapt its ownership, focus input and visual interfaces to the Codex host.
- Request system Live Updates for real Codex work and phone control, scroll the compact status, and bind stop actions to the original phone task.
- Disable the extra Xfwm compositor while retaining Electron's GPU rendering and the window manager.
- Build the paired GNU backend and local versionCode 57 APK in WSL using the original signing certificate. Include the Android 13+ accessibility input-method configuration required by focus input. Desktop installation, system island behavior and performance still await device qualification.

## 2026-10-20 — Supply-chain hardening

- Checkout without persisted credentials; GitHub Actions stay pinned by commit SHA; zizmor clean
  (vendored upstream workflows, which never run here, are ignored in `.github/zizmor.yml`).
- Dependabot for GitHub Actions with a 7-day cooldown; OpenSSF Scorecard workflow and README badge.

## 2026-10-14 — OpenAI Codex upstream alignment & documentation badges

- Add OpenAI Codex Desktop and repository stargazer badges to primary documentation.
- Establish active Q4 2026 engineering track focusing on upstream OpenAI runtime compatibility and automated ARM64 PRoot verification.
- Open public issue tracker roadmap items for upstream client synchronization and Android 15/16 test automation.

## 2026-09-11 — Recovery after Android terminates the native owner

- Fix an indefinite “Reprise de ChatGPT” state after Android kills the native
  owner while its Java service survives. Persist recovery intent, retire that
  Android runtime process and require complete quiescence before the next owner.
- Qualify r48/versionCode38 on the Fold with an owner-only SIGKILL: automatic
  recovery observed within 45 seconds, original marker and project/history bytes
  preserved, and real Android keyboard input verified after recovery.
- Add nine lifecycle regressions; 67 JVM lifecycle tests pass. Android's global
  process limit is unchanged, and peak process use remains a release requirement.

## Unreleased — Daily-use stabilization

- Retire Java executor workers after native cleanup and bind conversation/connector
  activations to their workspace generation, waiting for actual child exits.
- Refuse unknown official-client bytes and forged adapter receipts; recover
  interrupted ASAR publication. Deliver the admission-first guest launcher with
  the adapter in the APK.
- Build versionCode37 qualification candidates from explicit, inventoried native
  and toolchain inputs with APK content, source-closure and signing checks.
- Add concurrency and failure regressions to CI, an identity-bound read-only
  device baseline, and measurable daily-use/system-preservation gates.
- Prioritize dependable sessions, reproducible installation and safe client
  updates. Fresh installation and extended device qualification remain pending.

## 2026-09-11 — Showcase graphics recovery

- Preserve the static capture and disable unavailable 3D controls after graphics initialization or restoration failures.
- Clean up partial GPU resources, ignore stale texture callbacks and restore controls after successful recovery.
- Add seven scene lifecycle regression tests to public CI.

## 2026-09-11 — Fold8 handset and Remote cover display

- Correct the showcase model to Samsung's standard Galaxy Z Fold8 rear layout, with two cameras behind the right half of the inner display and the cover display behind the other half.
- Fix outward surface orientation and centered folding; add solid sidewalls to the camera island and lens rings.
- Show OpenAI's official Remote preview on the cover display, with readable text and preserved image proportions; document its provenance separately from the authentic Fold captures.

## 2026-09-11 — Repository maintenance

- Remove superseded Termux/QEMU launchers, one-off live-CDP experiments, the old launcher app and outdated publication drafts.
- Group maintained guest sources under `runtime/guest/` with byte-identical generated bundles; retain the compatibility shim and diagnostics under `compat/desktop-sandbox/`.
- Separate historical audits and release records from the root documentation; retain meaningful regression tests and document their prerequisites.
- Repair native PRoot regression runners for source-only checkouts and include additional existing host regression suites in the standard runner.
- Refresh the showcase screenshot in the README, ignore disposable test caches and document the source layout.

Notable changes to Codex are recorded here. Source preview versions describe the published implementation and its documentation; they do not certify a consumer installation or every device workflow.

## [Unreleased]

### Showcase and documentation

- Record the maintainer’s confirmation that Samsung Pay works on the development Fold in the showcase and compatibility documentation.

- Focus showcase copy on Codex, local projects, workspace tools and Android input; remove visible animation narration and capture-production notes while preserving image credits, accessible controls and alpha limitations.

- Restore the authentic Codex composer and session controls in the gallery and 3D screen; anonymize only the account name as `you@gmail.com` and its avatar. Document the two direct pixel edits and unchanged original interface.

- Select the showcase language automatically from the browser's preferred language: French for French preferences, English otherwise, with no visible selector.

- Move the showcase into the Julien Piron portfolio at `https://julienpiron.fr/foldgpt/` and publish its static source under `site/`.
- Use the application's exact vector icon and graphite/gold identity in the website and repository artwork.
- Replace simulated demonstrations with historical device captures and explicit media provenance. The interactive handset remains clearly identified as a WebGL visualization.
- Introduce a particle handset with rotation, fold controls, dispersion and reassembly, plus accessible controls and reduced-motion support.
- Link the README and product documentation to the canonical portfolio page and its authentic capture gallery.
- Align public credits with the julienpiron.fr brand and add the faithful banner export used for Open Graph and X link previews, with localized alternative text.

## [0.2.0-alpha.1] — 2026-09-11

The first named source preview opens Codex to contributors: an Android host for the Linux ARM64 ChatGPT desktop client, with desktop Codex and local project tools on a Galaxy Z Fold.

### Experience and implementation

- Android host, embedded Termux:X11 display, touch and keyboard integration, and a separate runtime service with recovery and explicit-stop handling.
- Debian/PRoot compatibility environment and a native execution layer for local commands, project files, Git, Python, and Node workflows.
- ARM64 workspace integration for document creation and rendering, including demonstrated DOCX, PPTX, XLSX, and PDF workflows.
- Version-specific desktop workspace adaptation and source recovery records for the open-source Codex execution engine.
- Android bridge plugin and supporting source for permission-based device integrations.

### Source distribution

- Restore Android application, installer, shell-loader configuration, native execution helpers, and build inputs omitted from the earlier public snapshot.
- Record vendored Termux:X11 and PRoot source provenance and explain dependency licenses and proprietary-client acquisition.
- Require a complete, explicitly selected native executor package for production-candidate builds; verify its assets and JNI inventory before assembling the final APK.

### Fixes

- Repair the native workspace admission path whose fallback to a guest path produced `EACCES` during local command execution.

### Documentation and collaboration

- Add a product overview, architecture diagram, compatibility matrix, FAQ, roadmap, and a documentation entry point.
- Add contribution and security-reporting guidance, structured issue forms, and a pull-request template.
- Separate product support statements from dated development evidence and publication drafts.

### Release boundaries

- Source only: no consumer APK, preconfigured Linux image, proprietary client package, or account data is included.
- The demonstrated target is the development Galaxy Z Fold 8. Clean-device installation, updates, Remote, and sustained simultaneous/background sessions remain under qualification.
- Android's shared phantom-process budget still applies. Multiple ordinary APKs do not create separate budgets; reducing process pressure must preserve independent conversations.
- Desktop runtime, files, and tools run locally. Model inference uses OpenAI's online services.

[0.2.0-alpha.1]: https://github.com/pironjulien/FoldGPT/releases/tag/v0.2.0-alpha.1
