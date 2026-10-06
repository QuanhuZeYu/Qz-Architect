# 捕获、保存、加载与预览实施计划

> **面向 agent 执行者：** 使用 executing-plans 按依赖顺序实施；若用户选择子代理驱动，使用 subagent-driven-development。步骤用复选框跟踪。

**目标：** 世界内容捕获为 PNG 蓝图卡片，释放捕获态后从文件重新加载，以独立于世界模拟的流程预览。

**架构：** 通用核心组织语义、作业与内容访问；平台采集独立快照，内容适配解释含义，文件实现负责编码与磁盘，客户端负责外观。按可运行的纵向增量推进，不以旧协议、旧 NBT 模型或旧渲染器作为新核心的中间格式。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、现有 GTNH Gradle conventions、Jabel、JDK 文件与 DEFLATE 能力、Qz-UILib。

**开发模式：** runtime-driven-development；架构正式稳定前不新增测试代码。

**Spec：** [首个里程碑架构细化](../specs/2026-10-02-rebuild-first-milestone-design.md)，并沿用其链接的捕获、存储、内容契约、调度、预览专题。

**状态：** 用户已明确授权按计划从简继续实现。任务 1 代码增量 `b1bbee2` 通过完整 build，用户已在指定 Prism GTNH 实例试跑；日志确认 129³ 选区捕获完成、PNG 重新查询成功，读取器再次完整校验该卡片并跨页查询成功。取消、重启与专用服务器等场景未取得证据。任务 2 实施中，后续按依赖推进；游戏操作继续交由用户。

## 全局约束

- 核心与共同语义不引用 Minecraft、Forge、NBT、GL 或 UILib 类型；客户端依赖不进入公共与服务端加载路径。
- 原版与第三方使用相同接入机制；专用适配组织通用能力调用，重复职责须显式替换，否则报告冲突。
- 单人捕获也走内置服务器。每次捕获独立 UUID，本体不可变；相同 UUID 不同本体哈希拒绝覆盖。
- 各轴坐标为 long；不靠整体积乘法分配蓝图，不把整份资料或索引驻留内存。实体保留小数位置和独立身份。
- 变化通知驱动按需更新；缓存有界、可失效、可释放。存储页、采集批次、网络分片与展示局部分别组织。
- UI 接入复用 UILib 的 scene、Signal／Computed、PaintCommand 和通用控件；世界外观走本仓自有展示流程，禁止业务模拟。
- 不增加旧格式兼容层、不做事后语义补全、不改依赖基线与发布策略。
- 代码增量运行完整 build；游戏启动需明确授权。未取得实机反馈时标注未验证，不用编译通过替代运行验收。
- 只暂存本任务文件；保留既有未提交删除。功能提交引用实际对应 issue；没有对应 issue 时说明，不编造编号。

## 范围与运行入口

首轮选用普通完整方块与空气、楼梯、箱子、床、掉落物实体。床验证部分捕获与跨批组合；掉落物验证小数位置、独有资料与同位置多实体。随后以一台普通单方块 GT 机器检验特殊配置与来源资料。实体关联和动画随有实际需求的适配逐步接通，不将它们或 GT 多块机器完整支持列为首轮完成条件。

这是内部链路的运行里程碑，不是全部玩家功能交付。开发入口只调用正式捕获、入库、读取与展示服务，不维护另一套业务。服务端用开发命令传入选区；客户端用本地卡片打开入口展示。独立服务器验收时人工复制原始 PNG 到客户端，再走正式本地入库校验；不能把人工复制说成自动传输已完成，也不能让客户端跨端直读服务端内存或文件句柄。完整 UI、实例同步、传输续传、建造与封面工作台由后续计划接续。

开发入口集中在平台的 dev 包，仅在显式开发配置下注册。正式选区与蓝图库入口接通并覆盖相同链路时，同一增量删除这些开发命令；通用服务、日志和读取能力保留。开发入口不改变正式权限约定，也不成为发布功能。

## 当前工程与文件组织

工作树为 `codex/rebuild-scratch`，规划基线为 `815c38b`。已读取现有生命周期入口与构建配置：

- `QzArchitect.java` 保留 Mod 身份、代理与生命周期转发。
- `CommonProxy.java` 当前注册旧捕获、网络、实例与内容能力；实现阶段将接线换到新运行装配。
- `ClientProxy.java` 当前集中旧控制器、HUD 与预览；实现阶段换到新客户端装配，保留公共／客户端隔离。
- 现有 `.java-version` 与 Gradle daemon 配置为 25，Jabel 输出遵循现有工程设置；不自行改为另一 Java 基线。
- `dependencies.gradle` 当前使用本地 Qz-UILib dev jar 与 GTNH 2.9.0-beta-3；本计划不更新 jar 或版本。旧源码留作参考，停止被新链路调用；不批量删文件、不通过修改旧测试来掩盖构建失败。

下面文件均位于 `src/main/java/club/heiqi/qz_architect/` 下，除上述入口外均为拟新建；类名为实施起点，可按局部职责合理调整，调整须同步调用方。不建立长期 `v2` 或 `legacy` 双轨协议。

| 位置 | 主要文件与职责 |
| --- | --- |
| `core/content/` | `SemanticValue.java`（带类型值）、`ContentEntry.java`（身份与可复用语义）、`RecordRef.java`（分区与标识）、`ContentRecord.java`（分类记录）、`ContentRegistry.java`（能力归属与替换） |
| `core/capture/` | `CaptureRequest.java`、`CaptureJob.java`、`SnapshotBatch.java`、`ContentAssembler.java`、`EntryLookup.java`；组织请求、交接、关联与条目复用 |
| `core/job/` | `JobScheduler.java`、`JobStep.java`；预算轮转、等待与唤醒 |
| `core/storage/` | `ContentWriteSession.java`、`ContentReader.java`、`ContentLease.java`；内容写入与只读访问契约 |
| `core/library/` | `BlueprintIdentity.java`、`BlueprintLibrary.java`、`SharedContentAccess.java`；身份、发布与用途生命周期 |
| `storage/binary/` | `ValueCodec.java`、`BodyWriter.java`、`BodyReader.java`、`IndexBuilder.java`、`SpillEntryLookup.java`、`SpillRelations.java`；独立编码、分层索引与临时整理 |
| `storage/png/` | `PngCardReader.java`、`PngCardWriter.java`、`BodyByteSource.java`、`CardValidator.java`；容器与连续本体访问 |
| `platform/forge/` | `ServerRuntime.java`、`ForgeCaptureSource.java`、`ForgeJobDriver.java`、`ForgeChunkAccess.java`；线程、快照、区块与生命周期 |
| `platform/forge/dev/` | `CaptureDevCommand.java`、`CardInspectCommand.java`；开发选区捕获与文件检查入口 |
| `content/vanilla/` | `VanillaContracts.java`；明确通用身份、属性、组成与库存契约 |
| `platform/forge/content/` | `VanillaCaptureAdapter.java`、`InventoryCapture.java`、`GtCaptureAdapter.java`；只解释平台资料 |
| `client/preview/` | `PreviewSession.java`、`PreviewPlanner.java`、`AppearanceRegistry.java`、`PreviewPart.java`；展示需求、局部任务和外观能力 |
| `client/platform/` | `ClientRuntime.java`、`PreviewBackend.java`、`ResourceChanges.java`、`VanillaAppearance.java`、`GtAppearance.java`；绘制资源、失效和纯外观实现 |
| `client/dev/` | `PreviewDevCommand.java`；打开原始 PNG、移动观察位置、切换显示条件与关闭 |

本表不要求一次建立所有空文件。辅助值类型归到使用它的职责包；只有真正被任务消费时才实现。已有 UILib API 以执行时所依赖 jar 和源码核实，不在这里发明新 API，也不为开发入口改造 UILib。

## 共用边界约定

以下是任务间接口草图，不是可复制编译的最终 Java 声明。参数所指数据含义固定，封装类与异常签名由实现者在对应接口附近写清；禁止把平台对象藏进通用值的 Object 字段。

```text
BlueprintIdentity = 捕获 UUID + 最终本体哈希
CaptureRequest = 服务器固定的世界标识、各轴选区端点、名称、捕获者 UUID
RecordRef = 分区身份 + 分区内 long 标识
ContentEntry = 命名空间内容身份 + 具名 SemanticValue 属性集合
ContentRecord = 格位／条目／组合／附加／实体／来源／缺口／扩展记录之一

JobScheduler.advance(截止时刻)                  // 一次只推进一个作业
CaptureJob.advance(截止时刻) -> JobStep         // 可继续、等待或终结
CaptureJob.cancel()                            // 停止新生产，仍承担收尾
ContentAssembler.accept(解释后的批次)          // 本作业后台顺序调用
ContentAssembler.finish()                      // 完成关联，禁止悬空引用
ContentWriteSession.append(ContentRecord)
ContentWriteSession.finish() -> 临时本体描述    // 不等于正式发布
BlueprintLibrary.publish(临时卡片) -> BlueprintIdentity
SharedContentAccess.acquire(BlueprintIdentity) -> ContentLease
ContentLease.reader() -> ContentReader
ContentReader.readCells(范围, 分批接收者)
ContentReader.readEntities(范围, 分批接收者)
ContentReader.readAttachments(目标引用, 分批接收者)
ContentLease.close()                           // 最后用途与在途读取结束才回收
PreviewSession.open(ContentLease, 展示条件)
PreviewSession.update(展示条件)
PreviewSession.close()                         // 解除用途并处理迟到结果
```

`SnapshotBatch` 在核心中只表达批次顺序、占用量与释放关系；实际快照由平台和对应适配之间的端口承载，核心不解读其 NBT。交接接收者取得所有权，发送者不再修改。后台结果只能投递信箱与唤醒，服务端在作业轮次内接续最终结果。

## 验证与提交通则

执行前核对实际 Git、JDK、实例目录及启动方式；这份计划未启动游戏，也未声称构建基线已通过。使用原有 wrapper 运行完整构建；禁止 PowerShell，命令通过 Node 子进程直接执行，先补齐 Windows 系统与用户环境。可直接调用 Java wrapper 主类避免批处理 shell：

```text
java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain build
```

任务内日志串联作业 UUID、采集序号、阶段、文件身份与异常；只记录定位需要的摘要，不输出整份库存或原始资料。探针只在阶段、等待原因与资源归属变化时记录，禁止逐格无界输出。用实际输入确认探针命中，再依反馈修正。正式文件校验不能依赖可关闭的断言。

每个任务的收尾均执行：完整 build → 已授权目标实例中操作 → 核对原始反馈 → 关闭临时诊断后复测受影响场景 → 只暂存本任务文件并本地提交。没有实机授权时完成代码与 build，明确留下运行验收缺口，在取得授权前不宣告里程碑完成。运行证据记录到执行时的简短任务笔记或对应代码注释，勿把预计结果填成实际结果。

## 任务 1：普通方块从世界到 PNG，再从文件读回

**开发模式：** runtime-driven-development。

**文件：** 新建表中 core/content、core/capture、core/job、core/storage、core/library 的本任务必要类，storage/binary、storage/png 的基本读写类，platform/forge 装配、采集、调度和 dev 入口；新建 VanillaContracts、VanillaCaptureAdapter。修改 CommonProxy 的生命周期接线；ClientProxy 暂只保留新公共生命周期转发，不注册旧捕获或预览。保留 QzArchitect 身份。

**消费与产出：** 无新业务前置依赖。建立共用边界中的捕获、写入、发布与读取接口，后续任务沿用。先支持已明确适配的普通完整方块与空气，其余内容保存来源记录；不以“没有 TileEntity”推断任意模组方块都是完整方块。

- [x] 定义 SemanticValue 与分类记录：布尔、各整数精度、浮点类型、文本、列表、属性集合、字节数组；缺省与明确空值分开。值编码以类型标签和长度边界组织，浮点保留原始位模式，同类型按位相等（区分正负零与不同 NaN 位模式），类型参与相等性，属性集合按名称比较、列表按顺序比较。未知业务属性与分区原样保留。为同一名称重复属性在构造边界报错。
- [x] 建立最小流水线与开发命令，先实现单作业完整闭环，但保留有界交接与安全取消。选区按轴遍历，宿主取得独立快照，后台解释、汇集、写入；调度与 Minecraft tick 通过 ForgeJobDriver 连接。开发命令在服务端接管时固定捕获者、名称和范围，空名称按规格生成；完成直接入库，不等待客户端保存。

```text
开发命令：/qz_capture_dev capture x1 y1 z1 x2 y2 z2 [名称]
开发命令：/qz_capture_dev status 作业UUID
开发命令：/qz_capture_dev cancel 作业UUID
开发命令：/qz_card_dev inspect 蓝图UUID
流水线：固定请求 -> 采集快照 -> 解释 -> append -> finish -> 校验 -> publish
检查入口：重新打开已发布 PNG -> 查询指定区域 -> 输出身份、分类计数和语义摘要
```

- [x] 实现独立本体、空间页与最小索引、片段 DEFLATE，压缩无收益保存原始片段。空间页尺寸写入本体，混合页以页内条目表连接记录引用、格位按固定顺序保存页内编号，单一页只写单一引用。目录直接可定位，引用与字节位置分离；实现阶段选定页尺寸、类型标签和读取限额并写在负责的代码中，不引入兼容迁移。
- [x] 用 JDK SHA-256 对最终本体字节流计算哈希，包含内部目录与索引，排除 PNG 外层定位表、封面、名称和所有者；PNG 使用占位图和大小受控的私有附属块，外层定位表映射连续本体区间。按 PNG 规范选择块名、校验 CRC、长度及布局，禁止整个本体放入一个内存数组。顶层定位信息有固定可发现入口；图片读取限制与本体读取限制分开。
- [x] 在服务端文件入口完成完整哈希、结构和引用校验后发布；发布后才报告成功。区分普通 PNG、损坏卡片、可用蓝图；未知契约不等于损坏。取消／失败清理临时文件，发布后不能再按临时产物删除。
- [ ] 取得游戏授权后，在目标存档选择含普通方块和空气的小区域捕获。关闭写入会话、释放汇集器后执行 inspect；对照实际位置、空气与内容身份。再正常退出并重启，通过卡片重新查询，证明数据来自磁盘。确认普通看图软件能显示占位图。完成通则中的 build、交付配置复测与本地提交。

**验收：** 从世界取得的数据以新语义经过 PNG 往返；重启不依赖捕获对象；服务端加载不触碰客户端类型。此任务只证明基础链路，不宣告大型内容支持完成。

## 任务 2：大型捕获、落盘整理与调度收尾

**开发模式：** runtime-driven-development；依赖任务 1。

**文件：** 扩展 CaptureJob、ContentAssembler、JobScheduler、ForgeCaptureSource、ForgeChunkAccess、BodyWriter／BodyReader；新建 IndexBuilder、SpillEntryLookup、SpillRelations，完善 EntryLookup 与 CardValidator。

**消费与产出：** 沿用 append／finish、JobStep 和分批读取接口。产出有界快照交接、磁盘候选查询、分层索引及等待唤醒行为；不改调用方为全量 List。

- [ ] 落实共享后台执行资源和每作业串行处理；排队及正在处理的快照均计入交接占用。结果转交、快照释放后才恢复余量。等待解除只回队，单次推进机会只选一个作业，不阻塞宿主线程。区块按当前工作申请与释放，后台不持有区块。

```text
advance:
  接续本作业已到达结果
  有时间且未取消且有交接余量且区块可用 -> 采集下一小段
  无可推进工作 -> 登记等待，返回
后台完成:
  释放快照占用 -> 投递结果及唤醒 -> 等作业再次轮到
```

- [ ] 条目查找先查有界缓存，再按摘要查磁盘候选；读取候选完整身份、属性名称、类型和值确认相等。索引与关联资料按批排序落盘、有限路数合并，目录超出单段时继续分层；未完成关联转存必要记录后释放原快照。大型来源字节资料按流交接，避免转换阶段重新聚合整份数据。
- [ ] 分批执行引用完整性检查与索引收尾；落盘去重集合支持实体加入时的来源 UUID 查询。统一清理本次捕获临时文件；正常停机取消未发布作业，下次启动清理异常残留，不恢复捕获断点。
- [ ] 在开发实例同时启动不同范围捕获，降低实际交接额度和后台处理速度以触发积压；核对宿主继续推进、单作业顺序、余量恢复与不重复回队。读取范围跨页、跨索引段，并用运行日志确认只读取所需索引与片段。
- [ ] 用足以触发实际落盘与多层索引的真实选区验收，记录实际配置、峰值占用和处理阶段；不得凭估算宣称内存恒定。分别在采集、等待、索引收尾与发布边界取消，核对结果与文件归属；在开发目录制造写入失败与异常退出残留，确认旧正式蓝图保留且临时资源清理。执行通则并提交。

**验收：** 积压暂停新采集，索引和条目不无界积累；取消不泄漏资源、不误删正式卡片。

## 任务 3：代表内容、附加资料、组合与实体

**开发模式：** runtime-driven-development；依赖任务 2。

**文件：** 扩展 VanillaContracts、ContentRegistry、VanillaCaptureAdapter、ForgeCaptureSource、ContentAssembler；新建 InventoryCapture；扩展分类记录、实体空间索引与附加索引。

**消费与产出：** 输入平台独立快照；产出正式语义、来源资料、缺口和明确组成线索。沿用 RecordRef 与分类记录，不让写入器解释 metadata。

- [ ] 接入楼梯的方向与半部、箱子的独立库存、床的实际组成、掉落物的小数位置／朝向／物品资料。平台身份到语义的映射留在适配器；缺少附加记录不自动补成空库存。来源 NBT 只存在于平台快照或标明类型的原始字节资料，不成为正式模型。

```text
专用适配存在 -> 解释本内容 -> 按明确范围调用普通库存能力
完全未解释方块 -> 来源对象 -> 格位引用来源对象
床组成 -> 汇集共同组合引用 -> 保存实际取得的角色与位置
实体 -> 首次符合选区的 UUID 生效 -> 独立实体引用 -> 按保存位置分桶
```

- [ ] 由适配器表达组合身份与角色，汇集器连接跨批、跨页组成；床只捕获头部或尾部仍保存实际部分，不补选区外格位。实体桶尺寸独立写入描述，查询先定位桶再按实际位置筛选；附加资料按格位或对象建立归属索引。同位置实体保持独立；选区外实体不占本轮去重集合，按采集序号决定首次有效记录。
- [ ] 建立关联资料的收尾边界：明确识别的跨选区实体组整组排除，未完成判定不发布实体记录或最终引用。首轮掉落物不要求新增骑乘适配；后续接入该适配时必须增加整组内／外场景，不能把未支持关系猜成已知。
- [ ] 在真实选区摆放不同朝向楼梯、库存相同但归属不同的箱子、跨采集边界的床、只包含一部分的床、同位置的多个掉落物，以及未配置正式适配的内容。捕获后从 PNG 重新查询，核对值类型、箱子归属、组合引用、实体去重与来源原始资料；通过移动实体跨批观察首次记录行为。
- [ ] 在开发注册配置中移除一种已有正式语义的解释能力后再读取文件，确认数据仍作为正式内容保留；重新捕获修正适配后的内容时生成新 UUID，旧文件不变。检查未声明的职责重复注册报冲突、显式替换只替换对应职责。执行通则并提交。

**验收：** 首轮代表内容语义及来源资料可往返，独有资料不被条目去重吞并；预览所需内容已经能从文件查询。

## 任务 4：从重新打开的卡片生成局部预览

**开发模式：** runtime-driven-development；依赖任务 3。

**文件：** 新建 PreviewSession、PreviewPlanner、AppearanceRegistry、PreviewPart、ClientRuntime、PreviewBackend、ResourceChanges、VanillaAppearance、PreviewDevCommand；修改 ClientProxy 接入新客户端装配；完善 ContentReader 的异步分批消费。

**消费与产出：** 输入重新校验并入库的 PNG 与 ContentLease；产出局部外观与客户端绘制资源。展示条件包含位置变换、模式、透明度、维度与视野需求，不存进共享内容。

- [ ] 开发入口从客户端本地卡片目录打开原始文件，走同一校验与内容访问层。先显示整体包围框和准备状态，再在共享时间预算内优先准备附近、视野内部分；准备与释放单元不绑定存储页。

```text
客户端开发命令：/qz_preview_dev open 文件名
客户端开发命令：/qz_preview_dev move 会话ID x y z
客户端开发命令：/qz_preview_dev mode 会话ID terrain|blocks
客户端开发命令：/qz_preview_dev opacity 会话ID 值
客户端开发命令：/qz_preview_dev close 会话ID
open -> 入库校验 -> acquire -> 查询局部 -> 外观解释 -> 客户端上传 -> 绘制
```

- [ ] 自行组织完整方块、楼梯、箱子、床与掉落物的形状和材质；空气无外观但保留明确空位。材质从当前资源取得；无法解释的内容占位并显示原因，未知附加资料不阻止已知主体展示。不创建活跃 TileEntity／Entity 来驱动原有更新或渲染生命周期。
- [ ] 地形模式剔除内部不可见面，逐方块模式保留相邻面；边界面准备按需读取相邻蓝图内容。组合查询取得完整记录但不扩大调用者的展示范围。实体候选查询结合外观范围，避免仅按中心位置裁掉大型外观；暂缺范围信息时保守保留候选。
- [ ] 绘制落实正常深度遮挡与透明度，不加穿墙或地形深度偏移。UI 状态如需面板或 HUD，使用 UILib 自有 scene、响应式状态和 PaintCommand；先核实当前依赖中的现有入口。
- [ ] 打开任务 3 卡片，对照方块状态、箱子与床形状、实体位置和占位；确认投影出现后现场库存、掉落物与世界状态未被修改。切换两种模式、透明度与位置，检查遮挡及边界面；在独立服务器捕获、人工复制原始卡片到客户端重复同一链路。执行通则并提交。

**验收：** 世界捕获 → PNG 保存 → 重新加载 → 预览贯通；预览不依赖捕获态或来源世界持续存在。

## 任务 5：共享读取、失效与离开展示后的收尾

**开发模式：** runtime-driven-development；依赖任务 4。

**文件：** 完善 SharedContentAccess、ContentLease、PngCardReader、PreviewSession、PreviewPlanner、ResourceChanges、PreviewBackend 与 ClientRuntime。

**消费与产出：** 同身份共享只读本体；每个用途独立持有 ContentLease。后台准备结果携带依赖代次和资源归属，过时只释放，不重新挂回展示。

- [ ] 有界缓存按本体身份共享，读取结果在使用期间有效；最后用途关闭后等待在途读取收尾，再关闭文件与释放缓存。持久卡片不随展示关闭删除。文件变化由平台观察并通知失效，重新使用前完成校验；校验状态绑定实际文件身份，不能只按路径缓存。

```text
同一卡片打开 A、B -> 共用本体，分别持有显示条件
关闭 A -> 释放 A 外观，B 仍可使用
B 关闭且读取未完 -> 等读取安全收尾 -> 释放共享缓存与文件
后台返回 -> 依赖代次仍适用则采用，否则释放返回的资源
```

- [ ] 平移与透明度尽量复用外观；模式变化只重建受影响局部。资源重载推进外观代次并按现有需求重新准备，其余有效部分继续显示；断线、切换维度及关闭需求释放所属资源。配置、窗口与资源变化接入已有变化通道，不每帧重读整个蓝图。
- [ ] 卡片封面或名称更新通过临时完整卡片替换，原样保留本体字节与哈希；在打开文件时协调替换与在途读取。按 Windows 实际文件语义选择关闭重开或稳定读句柄策略，以本体不混读、旧请求安全收尾为准，不预先假定文件可随时覆盖。
- [ ] 实机同时打开同一卡片，分别移动、切换模式与透明度，再关闭其中一个；核对另一个不受影响。准备期间关闭、切换维度、断线、重载资源，核对迟到结果不重新显示，文件句柄与缓存最终释放。
- [ ] 在开发目录使用原始 PNG 副本验收外部替换、损坏片段、截断及只剩普通 PNG；检查报错、不以空气冒充。更新名称或封面后比较本体字节哈希，确认身份不变；同 UUID 不同本体拒绝替换原文件。执行通则并提交。

**验收：** 同内容多用途可以共享，实例展示互不串扰；释放、迟到结果及外部文件变化均有明确归属。

## 任务 6：代表性 GT 内容与整条链路收束

**开发模式：** runtime-driven-development；依赖任务 5。

**文件：** 新建 GtCaptureAdapter、GtAppearance，扩展内容注册接线；只在实际共用时提取库存等通用能力。必要的长期契约解释放对应类注释，更新已有面向贡献者的接入文档时先核对其旧内容。

**消费与产出：** 沿用专用适配、附加资料与外观职责入口；不新增中央 metadata 映射或 GT 专用存储格式。

- [ ] 在所用 GTNH 实例选择一台可取得配置和库存的普通单方块机器，记录注册身份、运行版本与实际支持字段。正式解释已经明确的朝向、配置和普通库存；特殊槽、覆盖板等未解释字段保留来源资料，不冒充已支持。

```text
机器快照 -> GT 专用解释 -> 明确普通槽调用库存能力
         -> 其余原始资料保留 -> 统一分类写入
加载 -> GT 外观能力 -> 静态外观／明确已保存状态 -> 自有 backend
```

- [ ] 实现外观所需的最小支持，能安全复用的贴图和纯模型可复用；不能隔离业务副作用的路径自行绘制，未支持部分占位。首轮可保持静态；如选择显示动画，只由展示时间和明确保存状态计算，离开不推进、不补跑，不凭空显示生产中。
- [ ] 捕获、保存、关闭、重开并预览机器，对照配置和库存归属及来源资料。观察机器的生产、能量、库存未因投影而变化；关闭临时诊断后重跑。
- [ ] 在同一最终构建复跑基础代表内容、积压取消、共享读取与资源失效的受影响场景；记录环境、操作、原始反馈和实际剩余能力缺口。最终自查核心依赖、旧运行入口是否仍误注册、开发入口关闭后的生命周期和服务端加载；完成完整 build 并提交。

**验收：** 通用结构承载实际模组内容，未知资料仍在。用户随后明确授权在本隔离 worktree 从简尽可能实现完整 spec，里程碑仅作实施顺序；达到本节点后继续按后续专题依赖推进玩家入口、传输与实例业务，不把里程碑完成当作全部需求完成。实机继续由用户执行。

## 规格覆盖与交接

| 架构细化章节 | 本计划落实 |
| --- | --- |
| 目的与边界 | 全局约束、文件组织及运行入口 |
| 捕获交接、批次与临时资料 | 任务 1、2、3 |
| 内容表达、归属与复用 | 任务 1、2、3、6 |
| 写入发布、本体编码与索引 | 任务 1、2 |
| 哈希、PNG 与入库校验 | 任务 1、5 |
| 共享读取与局部展示 | 任务 4、5 |
| 纯外观、动画边界与代表内容 | 任务 3、4、6；动画随实际支持接通 |

**评审关注：** 按任务验收，无额外项。未知契约读取、取消与发布交错、文件外部替换、Windows 打开句柄和迟到展示结果等实际边界已归入对应任务。

实施建议由本会话按顺序执行，接口联系紧密，无需为每个小步骤复制上下文。执行前沿用已有隔离工作树并核对状态；先完成任务 1 的可运行最小链路，再依据运行反馈调整局部参数。每步的代码完成、构建通过、实机验收分别记录，计划勾选不代替证据。
