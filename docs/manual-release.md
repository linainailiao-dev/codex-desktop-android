# 手动 Actions 构建与发布

工作流 [manual-full-apk.yml](../.github/workflows/manual-full-apk.yml) 只接受手动 `workflow_dispatch`，不会因 push 或 PR 自动发布。运行它会生成原生完整包并发布 Release；仅修改源码不代表授权触发工作流。

构建从 `version.properties` 读取四段版本号和 versionCode。后端严格使用源码中的 Termux 包锁文件。桌面输入可选择签名索引中的版本或 `latest`；选定版本会先冻结并检查 ASAR 适配。

流水线分别获取原生库基线、Termux 包、Debian、Mesa 和桌面。该工作流仅构建原生完整版，使用 `--variant release --native-full`，只采用桌面和镜像的描述文件，保留内置 Termux，排除专有客户端与 Linux 镜像归档。每个可复用组件有源码配方指纹与文件清单，缓存不匹配时会重新构建。Debian 镜像仅含前端，不依赖后端 Rust 编译。APK 组装时核对包名、独立签名、资源绑定与小于 2 GiB 的附件限制。

上游原生库按 [native-baseline.json](../config/android/native-baseline.json) 的原版证书校验。新 APK 使用包名 `com.ai.ncode`，输出签名按 [signing-certificate.sha256](../config/android/signing-certificate.sha256) 校验。本次签名的别名为 `ncode`。自建独立版本时只替换输出证书的公开指纹。需要覆盖升级时请保留同一密钥和指纹。

仓库 Actions Secrets 需要 `CODEX_KEYSTORE_BASE64`。如私钥不是默认 debug 参数，还需配置 `CODEX_SIGNING_STORE_PASSWORD`、`CODEX_SIGNING_KEY_PASSWORD`、`CODEX_SIGNING_KEY_ALIAS`。工作流仅在签名步骤落盘私钥，完成后删除；私钥不进入 artifact。

可选输入 `rebuild` 指定重新生成 base、mesa、termux 或全部组件。`version_code` 默认使用源码值，正式新版本应先递增源码版本；`release_tag` 默认 `v<四段版本号>`。存在的已发布 Release 和非本次任务创建的草稿会被保留。

发布说明来自 `config/android/release-notes.txt`。上传先进入本次构建拥有的草稿，核对附件摘要后才发布；上传中断后只恢复该草稿缺失或不完整的附件。

当前架构迁移的整条 hosted 工作流仍需首次实际运行验证，本地测试不宣称已完成云端发布验收。[本地构建](build.md)
