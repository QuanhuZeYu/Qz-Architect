# Architect 实机运行工具

[architect_runtime.py](architect_runtime.py) 是供人和 agent 使用的持久 Python 工具，依赖 Python 3.10+ 标准库。它观察和驱动已安装 Mod 的正式页面，不是测试套件，不生成假蓝图，也不自动创建世界或批量执行业务动作。

## 实例与开关

默认从仓库忽略的 [.superpowers/runtime-target.json](../../.superpowers/runtime-target.json) 读取绝对 `instance` 路径；该文件不入 Git，只使用其中的 `instance` 字段。可在子命令前后给 `--instance "D:\...\instances\RC2"` 覆盖。接受 Prism 实例根（含唯一的 `.minecraft` 或 `minecraft`）或已有 `mods` 的游戏根，拒绝歧义路径、相对实例路径及受限目录中的 symlink/junction。

探针默认关闭。启动前执行 `enable` 写入游戏根下的 `qz_architect/runtime/enable`，或给游戏 JVM 增加 `-Dqz.architect.runtimeProbe=true`。显式 `disable` 标记优先于 JVM 开关；不读取或覆盖任何服务端解码、建造或传输限额属性。

`start` 在后台做一次开关检查；未启用时不创建诊断目录，句柄随后成为无操作实例并释放后台资源。因此游戏已经以关闭状态启动后，`enable` 只准备下次启动，必须正常退出并重启。活动探针收到 `disable` 的目录事件后立即停止接收，随后在客户端域退休；不靠每帧扫描标记。

```text
python scripts/runtime/architect_runtime.py --help
python scripts/runtime/architect_runtime.py status --offline
python scripts/runtime/architect_runtime.py enable
python scripts/runtime/architect_runtime.py status --timeout 10
python scripts/runtime/architect_runtime.py disable
```

`status --offline` 只读标记与最近状态；`status` 在有启用迹象时发送带 id 的实时只读请求。标记存在不能证明游戏已经加载探针。超时会记录缺响应的原因，不重试语义操作。

## 快照与正式控件

```text
python scripts/runtime/architect_runtime.py request --op snapshot --timeout 20
```

响应 JSON 包含 `id`、`probeSession`、`screenGeneration`、`status`、`reason` 与 `responseFile`。快照只在客户端线程采集，含真实 `Tags.VERSION`、Loader 已加载的 `qz_uilib` 版本、CodeSource、GUI/世界/连接存在事实、可用的档案状态、semantics 树、视口、字体代际/呈现读数、主题选择、草稿/选中投影/供料槽/公开回执与 `ArchitectTransport.probeSnapshot()`。未公开或未出现的字段带真实缺数据原因，不反射 controller 私有状态。

CodeSource 的 SHA256 在后台计算，表示采样时磁盘上的 JAR，不声称是内存中已加载 class 的摘要。开发目录、无 CodeSource、读取失败、体积超限或哈希期间文件变化均明确记录；`Tags.VERSION` 与 Loader 版本才是本次进程实际加载的版本事实。

以下 `<response.json>` 替换为上次响应给出的真实 `responseFile` 路径。每次换屏后重新快照，不能沿用旧页面代际：

```text
python scripts/runtime/architect_runtime.py request --op open --page settings --from-snapshot "<response.json>"
python scripts/runtime/architect_runtime.py request --op open --page library --from-snapshot "<response.json>"
python scripts/runtime/architect_runtime.py request --op open --page console --from-snapshot "<response.json>"
python scripts/runtime/architect_runtime.py request --op open --page hudlayout --from-snapshot "<response.json>"
```

`settings` 是客户端配置页；`hudlayout` 是父侧正式 HUD 布局页。档案与投影入口要求已进入世界，工具不会创建世界。打开请求等待实际当前屏幕，结果 `opened` 只表示屏幕已出现。

从 `snapshot.page.entries` 的 `values.name/role`、`enabled` 与 `actions` 查找控件，复制该次真实挂载的 `id`。下面每条命令只向一个明确目标发起一次动作；也可不用响应文件而显式给 `--session <probeSession> --generation <screenGeneration>`。

```text
python scripts/runtime/architect_runtime.py request --op invoke --target "<真实挂载UUID>" --from-snapshot "<response.json>"
python scripts/runtime/architect_runtime.py request --op select --target "<真实挂载UUID>" --from-snapshot "<response.json>"
python scripts/runtime/architect_runtime.py request --op text --target "<真实挂载UUID>" --text "实际输入" --from-snapshot "<response.json>"
```

`invoke` 精确调用 `SceneSemanticRequest.of(id, ACTIVATE)`；`select` 对应 `SELECT`；`text` 对应 `SceneSemanticRequest.text(id, value)`。全部经过正式 `MinecraftSceneScreen.semantic(request)`，沿原 handler、启用/模态/页面生命周期门禁结算，不模拟原生键盘或鼠标，不回退到原版 GUI 实现。没有挂载 id、动作不公开、控件 disabled、会话/屏幕过期、非正式宿主或超时都会给出具体原因。

`semantic_completed` 下的 `semanticResult=APPLIED` 只说明正式 handler 和 Effect 已结算；`REJECTED/CLOSED` 是真实正式结果。业务是否受理、建造/供料是否成功，应再次快照并对照业务 `requestId`、投影 id 以及完整 run identity（epoch/projectionId/operation/attempt/supplyMode）。脚本不会把这些结果硬编码为 PASS。建造、终结、供料、删除等动作仅能由用户逐条明确的语义目标命令触发，继续走页面原门禁。

## 采集与部署

```text
python scripts/runtime/architect_runtime.py collect
python scripts/runtime/architect_runtime.py collect --include-log --output "D:\...\evidence.zip"
python scripts/runtime/architect_runtime.py deploy --instance "D:\...\instances\RC2" --jar "D:\...\Qz-Architect.jar" --dry-run
python scripts/runtime/architect_runtime.py deploy --instance "D:\...\instances\RC2" --jar "D:\...\Qz-Architect.jar" --sha256 "<实际源包SHA256>"
python scripts/runtime/architect_runtime.py launch --instance "D:\...\instances\RC2" --launcher "D:\...\prismlauncher.exe"
```

`collect` 只打包受限目录中的状态、最近单响应和有界 JSONL；可选日志仅摘选 Architect 标记行并脱敏，不收启动器日志、账户、原始启动参数或整份环境。默认 ZIP 放仓库忽略的运行采集目录；输出 manifest 的条数、体积、缺项与 SHA256 由代码据实计算。采集不判定实机行为通过，也不包含冒充实机的浏览器截图。

`deploy` 必须明确实例（CLI 或已配置绝对实例）和源 JAR。先读元数据/主类确认纯 `qz_architect` 包，拒绝含 UILib/Miner 类或其他 Mod id 的混合包。只检查 Forge 扫描的 `mods` 根与 `mods/1.7.10`；旧 Architect 包从该目录移入诊断目录的专属备份，逐个验证“源位置已不存在 + 备份 SHA256 一致”，再安装已校验的暂存新包并验证安装 SHA256。其他 Mod 文件没有写入口；部署后核对它们的大小和修改时间。备份清单保留源/旧/新摘要。失败时只在内容仍可证明一致且原位置空闲的范围内恢复旧包，不能恢复时明确保留现场与原因。

部署在关键写入批次前重扫进程：目标实例仍在运行、Java 进程身份无法排除，或无法读取进程信息时均拒绝，不强杀。仅明确的 Gradle daemon/worker/wrapper 主类被排除。Windows 通过 ctypes 读取最小进程信息，只在内存中识别实例/主类，输出仅 PID、可执行名与分类。请在事务期间保持游戏正常退出。探针不会部署 UILib、Miner 或上游附属制品。

`launch` 只返回 Prism 启动参数列表，`executed=false`；不启动进程、不改变窗口焦点或尺寸。实际启游由用户/主线在确认构建与部署后执行。

## 接入合同与有界资源

[ArchitectRuntimeProbe](../../src/main/java/club/heiqi/qz_architect/client/runtime/ArchitectRuntimeProbe.java) 提供以下确切装配；所有生命周期调用归同一客户端线程：

```java
ArchitectRuntimeProbe probe = ArchitectRuntimeProbe.start(proxy); // 非空；后台读取开关，disabled 后无操作
// 客户端 END tick，先推进共享 ArchitectClientRuntime.tick()：
probe.tick();
// 客户端注册退休：
probe.close();
```

父侧提供 `placementController()`、`captureController()`、`hudLayoutScreen(GuiScreen parent)`。后台先经 `ArchitectClientRuntime.post(Runnable)` 的有界宿主队列回到客户端域，不从 worker 读取 ReactiveDomain。关闭会退休已接收但未执行的请求、关闭 WatchService，并让有界 I/O 队列完成后退出；客户端不等待磁盘或 JAR 哈希。

收件箱只接受 `<安全id>.json` 普通文件，`id` 必须与文件名相同且不复用；必要字段为 `op` 与 `expiresAtEpochMillis`。命令有效期不超过源码声明的本机上限，页面操作另需当前会话/屏幕代际。没有路径、脚本执行或环境操作字段。脚本用原子替换投递；探针读取后移除已消费命令，保留有界单响应与 JSONL。大量积压、队列满、输出体积超限和 I/O 失败都有真实拒绝/缺响应事实，不能作为业务成功证据。
