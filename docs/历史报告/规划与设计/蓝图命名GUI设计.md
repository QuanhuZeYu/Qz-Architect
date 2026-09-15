# 蓝图命名 GUI 宏观设计

> 本文档是「蓝图命名 GUI」能力的**宏观设计**（类/接口/流程/交互，不含实现代码）。所有类名、方法名、图编号均以当前工作树源码与 `docs/历史报告/规划与设计/主逻辑流程.md` 为准；未确认处标注「待确认」。
> 设计基线：HEAD `779d8f7`，工作树含适配器未提交改动（与本设计无交集，实施时保留避开）。

---

## 一、需求与范围

用户需求拆为两个能力：

- **能力 B：创建后命名**。「创建蓝图后先插入 GUI 输入蓝图名称」的含义确定为：**捕获流程走到数据到手后，先弹出命名界面让玩家输入名称，确认后才完成保存**。默认值预填现有默认名，玩家可直接确认、跳过或自定义。
- **能力 A：重命名**。对已保存的本地蓝图文件，允许修改其显示名称（`BlueprintHeader.name`）。

范围界定：

- 只改**客户端本地蓝图档案**（`<mcDataDir>/qz_architect/blueprints/*.qzbp`）的显示名，不涉及放置事务、不涉及服务器。
- 不设计「另存为」、不设计蓝图删除/移动/复制等管理功能（现有浏览器只做放置入口，管理能力范围扩大的话另立任务）。
- 不做任何网络协议改动。

---

## 二、现状调研结论

### 2.1 命名现状

| 事实 | 依据 |
| --- | --- |
| `BlueprintHeader` 不可变（`final` 类 + `final` 字段），name 构造时校验：`StateValue.requireStrictUnicode`（合法 UTF-8，REPORT 模式）+ 非空；**无长度上限、无字符白名单**（中文名可直接写入） | `blueprint/model/BlueprintHeader.java`、`blueprint/model/StateValue.java:252` |
| 默认名 = `"Capture " + displayTime`，displayTime 形如 `yyyy-MM-dd HH:mm:ss UTC`，由 `CaptureIdentity.create()` 生成 | `client/ClientBlueprintCaptureController.java:238`（多人 fallback header）与 `:301`（服务器请求帧 name） |
| 文件名与 header.name **解耦**：文件 stem = `"capture-" + identity.token`（token = `yyyyMMdd-HHmmss-SSS` + 去横线 UUID），由 `AtomicBlueprintStore.requireFileStem` 限制为 `[A-Za-z0-9_-]{1,128}` | `ClientBlueprintCaptureController.java:263/349`、`client/capture/AtomicBlueprintStore.java:90` |
| 保存位置：`<mcDataDir>/qz_architect/blueprints/<stem>.qzbp`，客户端本地；临时文件 + flush + `fd.sync` + `ATOMIC_MOVE`；**目标已存在抛 `FileAlreadyExistsException`（只有"新建"语义，无覆盖/重写能力）** | `AtomicBlueprintStore.java:55-84` |
| QZBP v2 头部布局：`MAGIC(4B)` + `varUInt(version)` + `str(id)` + `str(name)` + `varUInt(sizeX/Y/Z)` + cells…；`writeString` = `varUInt(UTF-8 字节长)` + 字节。**name 是变长编码，改名会改变头部总长度 → 不可能原地改字节，必须整文件重写** | `blueprint/io/QzbpBinaryCodec.java:69-77/370-386` |

结论：显示名（header.name）可自由取中文等任意合法 Unicode；文件名保持机器友好 token，二者天然分离，重命名只动 header.name 即可。

### 2.2 保存链路（捕获完成回调点）

- 图 3.1 流程：第三次按键 `confirmPreview` → 生成 `CaptureIdentity` → 单人局 `requestServerCapture`（QZCR v1 请求帧已含 `blueprintId/name` 字段）→ 服务器采样 → 客户端 `onServerCaptureResult`（核对 requestId/世界/维度/preview）→ `store.saveBytes(qzbp, stem)`；多人局 `captureLocally`（坑 1 chunk 校验）→ 构造 header → `store.save(header, source, stem)`。
- 两条路径收尾一致：`previewSession.confirm()` + `clearSelection()` + 聊天提示保存路径。
- 关键调用点：`ClientBlueprintCaptureController.captureLocally`（:263 落盘）与 `onServerCaptureResult`（:349 落盘）。

### 2.3 现有 GUI 体系

- `client/screen/` 仅两个类：`BlueprintBrowserScreen`（文件浏览器，放置入口）与 `BlueprintPlacementScreen`（放置控制台）。
- 二者均为 **Qz-UILib Scene UI**：`McScreenBridge`（`extends GuiScreen`）+ `AbstractSceneHostWidget` + `LwjglInputSource(new LwjglStateReader())`；开屏经 `UiScreenManager.getInstance().enqueue(...)` + `minecraft.displayGuiScreen(...)`。
- 输入组件能力（Qz-UILib 工作树调研）：
  - `ui.scene.control.SceneTextInput`：受控文本输入组件，`Props(ReadableSignal<String> value, …, String placeholder, int maxLength, SceneInputType type, onChange)`，支持 TEXT/PASSWORD；配套 `SceneAutocomplete`。
  - `McScreenBridge` 内置 `SceneLwjgl3ifyTextBridge`：反射调用 lwjgl3ify `inputEvents.beginTextInput/endTextInput` 并注册 `onTextEvent`，文本经 `surface.pushText` 进入 scene（`LwjglInputSource` 的 `externalTextMode` 通道）——这是**中文 IME 输入的正规路径**。
  - **待确认**：Architect 依赖 JitPack `Qz-UILib:4.6.2:dev`，而本地 UILib 工作树当前分支为 `feat/ui-projection-material-item`（含大量未提交改动）；`SceneTextInput` 与 `SceneLwjgl3ifyTextBridge` 是否已在 4.6.2 dev 快照内**待确认**（见第七节）。
- 1.7.10 原版 `GuiTextField`：原版 `GuiScreen` 无文本输入回调（`textInput` 事件是 1.8+ 的），IME 组合文本不产生 `keyTyped(char,int)`；lwjgl3ify 的 `onTextEvent` 若不接入，**原版 GuiTextField 无法可靠输入中文**。

### 2.4 有无蓝图管理/列表界面

有且仅有一个列表界面：`BlueprintBrowserScreen`（放置入口）。`BlueprintFileLoader.list()` 返回 `Entry{path, byteLength}`，**不读取、不显示 header.name**；列表行只有「选择」动作，无任何管理操作（无重命名、删除、复制）。因此：

- 「重命名」入口最自然的位置就是这个浏览器（行级操作）；
- 浏览器要显示/编辑显示名，需让 `Entry` 携带 header.name（列表时轻量读取头部）。

### 2.5 重命名持久化事实

- `QzbpCodec` 已有 `write(Blueprint, OutputStream)` 与 `read(InputStream, BlueprintDecodePolicy)`；`readTo` 需要 sink 消费全部 cell（**无 header-only 读取 API**）。
- 重命名 = 读全量 → 解码 → `new BlueprintHeader(同 id, 同尺寸, 新 name)` → 重建 Blueprint → `QzbpCodec.write` 重写同路径文件（复用临时文件 + `ATOMIC_MOVE` 原子替换模式）。文件名不变 → `BlueprintFileLoader.Entry.path` 不变。
- `BlueprintHeader.equals/hashCode` 含 name——仅影响等值比较，放置链路以 `ContentId`/尺寸为准，改名不影响放置。

### 2.6 网络/服务器侧

- 蓝图保存全部发生在客户端本地（`AtomicBlueprintStore` 只被 `ClientBlueprintCaptureController` 客户端侧调用）；QZCR v1 请求帧已带 name 字段（服务器只是把名字写进它生成的 header 再回传字节）。
- 重命名是纯本地文件操作。**结论：本设计无网络协议影响、无服务器改动。**

---

## 三、对照流程图接入点

对照 `docs/历史报告/规划与设计/主逻辑流程.md`：

- **图 3.1（选区与交互时序）**：`confirmPreview` 生成 `CaptureIdentity` 后、分流（`requestServerCapture` / `captureLocally`）**之前**，插入命名界面节点——主推接入点 P1（先命名、后采样，两条路径统一携带 name，零重编码）。
- **图 3.2（采样生成数据模型）**：命名发生在该图整条链路的上游（header 构造前）；命名确认后两条路径行为与现状一致，仅 header.name / 请求帧 name 变为用户输入。
- **图 7.1（capture QZCR v1）**：请求帧已含 name 字段，无协议改动；命名框期间不发送任何请求。
- **图 1（模块总览）**：`client.screen` 从「Browser / Placement」扩展为「Browser / Placement / Naming」；`blueprint.io` 无变化（复用现有 codec）。

接入点对比（供用户拍板）：

| 方案 | 时机 | 优点 | 代价/风险 |
| --- | --- | --- | --- |
| **P1（主推）** | `confirmPreview` 生成身份后、发起采样前弹框 | 单人/多人路径统一；本地 header.name 与服务器请求帧 name 直接携带，**零重编码**；协议无需改 | 命名发生在采样之前（字面上不是"捕获完成后"）；单机服务器路径玩家命名期间服务器已在等待请求（无请求发出，无超时问题，pending 为空） |
| P2（贴合字面需求） | 数据到手后、落盘前弹框 | 严格"捕获完成后命名" | 多人 fallback 路径零成本（header 未写盘）；**单人服务器路径拿到的是 qzbp 字节，header.name 已在字节里**：要么全量 decode → 重建 header → re-encode（大蓝图 CPU/内存成本高），要么新增「二进制 header 替换」低层工具（纯字节级换头部，cell 区原样拼接，但要为文件格式新增侵入性 API） |
| P2 变体（先存后改） | 先按默认名落盘，命名确认后调用"重命名"能力改名 | 复用能力 A | 写两次盘；两条路径仍一致但多一次 IO；体验上"已保存"提示要延后 |

**推荐 P1**：把「命名」并入捕获确认动作（第三次按键后立刻弹框，体验上仍是"创建蓝图时先输入名称"），实现面最小、无格式风险。若用户坚持"采样完成后命名"，则采用 P2 并接受单人服务器路径的 header 重写成本（见第八节拆分）。

接入点 mermaid（≤15 节点，P1）：

```mermaid
flowchart TD
    Key["第三次按键 confirmPreview<br/>（图 3.1）"] --> Id["生成 CaptureIdentity<br/>（token/displayTime 保留现状）"]
    Id --> Name["弹出 BlueprintNamingScreen<br/>预填默认名 Capture displayTime"]
    Name -->|"确认"| Use["携带自定义 name 分流"]
    Name -->|"跳过 / ESC"| Def["携带默认 name 分流"]
    Use --> Single{"isSingleplayer?"}
    Def --> Single
    Single -->|"是"| Svr["requestServerCapture<br/>Request.name = 用户输入（图 7.1）"]
    Single -->|"否"| Local["captureLocally<br/>new BlueprintHeader(…, name)（图 3.2）"]
    Svr --> SaveS["onServerCaptureResult → saveBytes"]
    Local --> SaveL["AtomicBlueprintStore.save"]
    SaveS --> Done["previewSession.confirm + 提示（现状不变）"]
    SaveL --> Done
```

---

## 四、交互设计

### 4.1 能力 B：创建后命名

- **弹出时机**：P1 方案下，玩家在捕获预览中按第三次确认键后，立即弹出命名界面（模态，替代游戏屏幕），预览保留（`previewSession` 仍 active，Ghost 预览继续渲染）。
- **默认值**：预填现有默认名 `"Capture yyyy-MM-dd HH:mm:ss UTC"`（即 `identity.displayTime` 生成的现状名字），全选态便于一键覆盖。
- **确认**：校验通过 → 用输入的名字继续捕获两条路径（P1）/完成保存（P2）。
- **跳过**：显式「跳过/使用默认名」按钮 → 等同现状行为（默认名）。
- **取消语义（ESC/关闭）**：推荐 **ESC 等价于「用默认名继续」**（与跳过一致），避免玩家误按 ESC 丢掉已完成选择的捕获；界面文案明示该语义。若需「取消并丢弃本次捕获」，提供次级「放弃捕获」按钮并在丢弃前二次确认——列为可调整决策（待用户确认）。
- **失败语义**：名字校验失败（超长/空白等）时不关闭界面，就地提示；保存失败（磁盘等）维持现状 `capture.failed` 提示。

### 4.2 能力 A：重命名

- **入口**：`BlueprintBrowserScreen` 列表行增加「重命名」操作（行 hover 显示操作按钮，或选中后底部操作区出现「重命名」按钮，具体交互待 UI 细化时定；宏观层面为「行级操作」）。
- **编辑对象**：`BlueprintHeader.name`（显示名）。**文件名（fileStem）不动**（保持 `capture-<token>.qzbp`，中文名不进文件名，规避文件系统与 `requireFileStem` 白名单问题）。
- **流程**：点击重命名 → 弹出 `BlueprintNamingScreen`（预填当前 header.name）→ 确认 → 读文件全量 → 解码 → 重建 header（同 id/尺寸、新 name）→ 原子重写同路径 → 关闭弹窗、刷新列表；取消/ESC → 不改任何东西。
- **持久化方式**：**改 header 重写文件（原子替换）**，不另存（「另存为」超出本需求）。依据 2.5：name 变长编码，无法原地改字节；整文件重写复用「临时文件 + ATOMIC_MOVE」既有模式。
- **失败处理**：读/解码/写任一失败 → 原文件保持不变（原子性保证），提示 `rename_failed`；文件在写入间隙被外部改变由大小稳定校验兜底。
- **列表展示**：浏览器列表行从「文件名」切换为「显示名（header.name）+ 文件名小字」，读取不到 header 的行回退显示文件名（兼容旧文件/异常文件）。

---

## 五、类与改动点设计

> 只给职责与关键方法签名，不写方法体。`client.*` 全部 `@SideOnly(Side.CLIENT)`；校验规则放 common 侧以便单测。

### 5.1 拟新增

1. **`blueprint/model/BlueprintNameRules`（common，纯逻辑，可单测）**
   - 职责：显示名的规范与校验（与 fileStem 规则分离）。
   - `static String validate(String name)` → 返回规范化后名字或抛 `IllegalArgumentException`（非空、合法 UTF-8、去首尾空白、长度上限、非法字符检查）。
   - `static String defaultName(String displayTime)` → 生成现状默认名（从 controller 迁移，收敛生成规则）。

2. **`client/screen/BlueprintNamingScreen`（client，Qz-UILib Scene UI）**
   - 职责：模态命名弹窗；预填默认/当前名；确认/跳过/放弃三个出口；就地校验反馈。
   - `BlueprintNamingScreen(GuiScreen returnScreen, String initialValue, NameCallback callback)`
   - 内部接口 `interface NameCallback { void onConfirm(String name); void onSkip(); void onCancel(); }`（回调在主线程，经 `UiScreenManager.enqueue` 或 screen 关闭点触发）。
   - 复用 `McScreenBridge` + `AbstractSceneHostWidget` + `SceneTextInput`（若可用，见第七节）。

3. **`client/placement/BlueprintFileRewriter`（client，或并入 `AtomicBlueprintStore`）**
   - 职责：对既有 `.qzbp` 文件的原子整文件重写（重命名落盘）。
   - `Path rewriteName(Path target, String newName) throws IOException`：读 → `PlacementBlueprints.decode` → 重建 `BlueprintHeader`（同 id/尺寸）与 `Blueprint` → `QzbpCodec.write` 到同目录临时文件 → flush + fd.sync + `ATOMIC_MOVE` 覆盖。
   - 命名建议：若并入 `AtomicBlueprintStore`，新增 `replace(Path existing, String newName)`；宏观层面推荐独立类，避免把「新建」与「改写」语义混在一起。

### 5.2 拟改动

4. **`ClientBlueprintCaptureController`（client）**
   - 改动点：`confirmPreview`（:203）生成 `CaptureIdentity` 后不再立即分流，改为弹 `BlueprintNamingScreen`（记录 pending 上下文 world/region/identity），回调后调 `requestServerCapture(world, region, identity, name)` / `captureLocally(world, region, identity, name)`。
   - 签名变化：`captureLocally` / `requestServerCapture` 增加 `String name` 参数；`onServerCaptureResult` 不变（字节里已含服务器写入的 name）。
   - 现状默认名生成逻辑迁移到 `BlueprintNameRules.defaultName`。

5. **`BlueprintFileLoader`（client.placement）**
   - `Entry` 增加可选显示名：`String getDisplayName()`（列表时轻量读取头部 name；读取失败为 null，UI 回退文件名）。
   - 新增 `String readHeaderName(Path path)`（读 magic/version/id/name 即可，不必消费 cell 区）。

6. **`BlueprintBrowserScreen`（client.screen）**
   - 列表行显示 `Entry.getDisplayName()` + 文件名副标题；行级「重命名」操作按钮 → 弹 `BlueprintNamingScreen`（预填当前名）→ 回调走 `BlueprintFileRewriter` → 刷新列表。
   - 需要一个新的回调接线（沿用现有 `consumeSelection/consumeCloseRequest` 的 Signal 模式）。

7. **`ClientBlueprintPlacementController`（client）**
   - 新增 `renameBlueprint(Entry entry, String newName)`（或在 screen 内直接持 `BlueprintFileRewriter`；宏观建议走 controller，与现有 screen→controller 单向依赖一致），负责重写与失败提示刷新。

8. **i18n（`assets/qz_architect/lang/*.lang`）**
   - 新增 key：命名标题/占位符/确认/跳过/放弃/校验错误/重命名成功与失败提示（沿用 `qz_architect.capture.*`、`qz_architect.placement.browser.*` 前缀风格）。

---

## 六、命名规则设计

| 项 | 规则 |
| --- | --- |
| 长度上限 | 显示名按 **UTF-8 字节数 ≤ 64**（建议值，待用户确认具体数字）校验；上限在 `BlueprintNameRules` 单点定义。现状 `BlueprintDecodePolicy.permissive()` 无上限、header 构造也不限长，但 GUI 输入应主动限长（`SceneTextInput` 自带 `maxLength` 也可做第一道限制） |
| 非法字符 | 现状约束仅为「合法 UTF-8 + 非空」；显示名允许中文等任意 Unicode（不含控制字符——建议显式拒绝 `\u0000` 等控制字符与换行，避免日志/UI 排版问题，**待确认**是否要更严格白名单） |
| 去空格 | 提交前 trim 首尾空白；trim 后为空 → 视为校验失败（或回退默认名，**待确认**） |
| 重名处理 | **允许重名**：`ContentId`（含时间戳+UUID token）才是唯一标识，name 仅是显示名；重名不影响文件唯一性、不影响放置。文件重写只覆盖原路径，不产生新文件，不存在文件冲突 |
| 显示名 vs 文件名 | 严格解耦，维持现状：显示名=header.name（自由 Unicode）；文件名=fileStem（`[A-Za-z0-9_-]{1,128}`，不可由用户直接改）。因此**不存在**「header.name 直接用于文件名」的风险——本仓库现状就是分离的（若未来某功能把 name 用作文件名需先过 `requireFileStem` 白名单，届时再评估转写规则） |
| 默认名策略 | 保留现状：`"Capture " + displayTime`（displayTime 含 UTC 标注）；命名框预填该值 |
| 兼容性 | 旧文件/第三方文件（非本 Mod 生成）若 header.name 超长或不规范：**读取展示不回写**（只显示），重命名时按新规则校验新值；不动旧数据 |

---

## 七、风险与待确认

1. **【待确认·高】UILib 4.6.2 dev 是否包含 `SceneTextInput` 与 `SceneLwjgl3ifyTextBridge`**。本地 UILib 工作树为 `feat/ui-projection-material-item` 分支，可能超前于 JitPack 4.6.2 快照。若 4.6.2 缺失：
   - 方案 a：升级 Architect 的 UILib 依赖到含输入组件的版本（跨仓依赖变更，**需用户确认**）；
   - 方案 b：退用原版 `GuiTextField`——1.7.10 无 IME 文本通道，中文输入不可靠，**不推荐**；
   - 方案 c：Architect 侧自行封装 lwjgl3ify `onTextEvent` 文本桥 + 自绘输入框（工作量与 UILib 场景体系脱节，仅作兜底）。
   - **实施第一步先做依赖能力验证**（静态确认 + 真机验证）。
2. **【风险】lwjgl3ify 运行时环境**。GTNH 2.9 约定默认启用 lwjgl3ify，但 Architect 未显式声明（`build.gradle.kts` 全走 gtnhconvention 约定）。若玩家环境无 lwjgl3ify，文本桥降级为 char 路径（ASCII 可用、中文不可用）。设计上：命名界面在降级环境仍可用（ASCII），中文输入能力随环境——**待确认**是否需要在降级时显式提示。
3. **【待确认】取消语义**：ESC = 用默认名继续保存（本设计推荐）vs ESC = 丢弃本次捕获。推荐理由：捕获选择成本高（三次按键+预览），误丢体验差。
4. **【待确认】长度上限与字符策略的具体值**：64 字节上限、控制字符是否显式拒绝、trim 后为空回退默认名还是报错。
5. **【已确认·无网络影响】依据**：保存链路全部客户端本地（`AtomicBlueprintStore` 仅在客户端 `ClientBlueprintCaptureController` 调用；QZCR v1 请求帧已含 name 字段、服务器不存储文件）；重命名为本地文件操作。**无网络协议改动、无服务器改动**。
6. **【低】重命名期间并发读**：Browser 打开时无放置会话；若恰有外部修改，`BlueprintFileLoader.load` 的大小稳定校验会报 `file_invalid`——现有行为已兜底，重写采用原子替换不产生半文件。
7. **【低】P2 方案的服务器路径 header 重写**：若用户选择 P2，需评估「全量 decode/re-encode」vs「二进制 header 替换工具」——后者引入对文件格式的低层侵入 API，建议避免，列待确认。
8. **【低】`BlueprintHeader` 不可变**：重命名必然新建对象，`equals/hashCode` 含 name——仅影响集合语义，无业务影响（已核实放置链路不按 name 索引）。

---

## 八、实施拆分建议

> 每步标注依赖；每步完成后跑目标仓授权的 `compileJava`（+新增单测 `compileTestJava`）再进入下一步。

1. **能力验证（前置，无代码）**
   - 静态确认 JitPack 4.6.2 dev 是否含 `SceneTextInput` / `SceneLwjgl3ifyTextBridge`（查依赖产物或最小可编译探针），真机验证 UILib 弹窗中文输入。
   - 决定 P1/P2、取消语义、长度上限三项待确认。
2. **命名规则层（common，无 GUI）**
   - 新增 `BlueprintNameRules` + 单测；默认名生成从 `ClientBlueprintCaptureController` 迁移。
   - 依赖：无。此步独立可交付。
3. **命名弹窗（能力 B，P1 路径）**
   - 新增 `BlueprintNamingScreen`；改动 `ClientBlueprintCaptureController`（confirmPreview 弹框、两个捕获方法加 name 参数）；i18n。
   - 依赖：步骤 1、2。
4. **重命名落盘（能力 A 的后端）**
   - 新增 `BlueprintFileRewriter`（原子重写）；`BlueprintFileLoader.Entry` 增加 displayName 与 header 轻量读取。
   - 依赖：步骤 1、2（复用解码/写码 API，无 GUI 依赖）。
5. **浏览器入口与展示（能力 A 的前端）**
   - 改动 `BlueprintBrowserScreen`（显示名展示 + 行级重命名按钮）、`ClientBlueprintPlacementController.renameBlueprint`；i18n。
   - 依赖：步骤 4。
6. **（可选）列表显示名增强与降级文案**
   - 无 displayName 文件回退显示、lwjgl3ify 降级提示（若第七节第 2 条决定需要）。
   - 依赖：步骤 5。
7. **真机验收与文档回填**
   - 真机走查：单机/多人捕获命名、跳过/ESC、重命名、异常文件、中文 IME；踩坑补记 `docs/反馈层/踩坑记录.md`；若流程有变化同步更新 `docs/历史报告/规划与设计/主逻辑流程.md` 图 3.1/3.2 与模块总览。

---

## 附：关键文件清单（现状）

| 文件 | 作用 |
| --- | --- |
| `blueprint/model/BlueprintHeader.java` | name 字段与校验（不可变） |
| `blueprint/model/StateValue.java` | `requireStrictUnicode`（:252） |
| `blueprint/io/QzbpBinaryCodec.java` / `QzbpCodec.java` | v2 格式读写、变长 name、`write(Blueprint, …)` |
| `client/capture/AtomicBlueprintStore.java` | 原子落盘（仅新建语义） |
| `client/ClientBlueprintCaptureController.java` | 捕获入口 `confirmPreview`(:203)、`captureLocally`(:228)、`requestServerCapture`(:278)、`onServerCaptureResult`(:318) |
| `client/placement/BlueprintFileLoader.java` | 列表/读取本地文件（`Entry` 无显示名） |
| `client/screen/BlueprintBrowserScreen.java` | 唯一列表界面（放置入口） |
| `client/ClientBlueprintPlacementController.java` | `openBrowser`(:51)、`selectBlueprint`(:70) |
| `docs/历史报告/规划与设计/主逻辑流程.md` | 图 3.1/3.2 捕获流程、图 7.1 capture 网络、图 1 模块总览 |
