# Qz-Architect

Qz-Architect 是面向 `Minecraft 1.7.10 + Forge 10.13.4.1614 + GTNH` 的**蓝图捕获 / 预览 / 放置**模组：
客户端框选两个角点，把世界区域采样成 QZBP v2 蓝图并原子落盘到本地；之后在本地蓝图档案中选择一份，
用 Ghost 精确模型实时预览、调整位置与朝向，再提交给服务器权威事务放置。

## 快速上手

### 运行依赖

- **Qz-UILib**：硬依赖，运行期由整合包提供，发布包不内嵌；`@Mod` 依赖声明为 `required-after:qz_uilib@[4.11.0,5.0.0)`，开发期消费 `libs/qz_uilib-4.11.0-4-0.40+883888b20e-dirty-dev.jar`（Qz-UILib commit `883888b20e` 的本机构建，4.11.0 tag 之后 40 个提交）——依赖件与声明区间两处改版必须同改，4.11.x 与 4.10.x 不承诺混用。
- **Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3**。
- 开发 JDK 25 搭配 `enableModernJavaSyntax = jabel`，产物保持 Java 8 bytecode。
- 依赖方向固定为 `Qz-Architect -> Qz-UILib`，不建立反向依赖。

### 入口与按键

捕获只用一个按键，注册在「按键设置 → Qz Architect」分类下，**默认不绑定**，需要玩家自行指定：

| 作用 | 绑定 |
|------|------|
| 推进蓝图捕获（设第一角 → 进入预览 → 保存） | `key.qz_architect.capture.advance` |
| 取消当前选区或预览 | 同一按键 + 潜行 |

键位默认留空是有意的：GTNH 键位表拥挤，任何默认键都可能与整合包冲突。作为补偿，入口不依赖热键——进入世界时会有一条一次性提示告诉你去哪里绑定，蓝图档案与放置面板则挂在**建筑师工具物品**上。

### 建筑师工具

| 获取 | 用途 |
|------|------|
| 合成：纸 ×3 ＋ 指南针 ×1 ＋ 木棍 ×1（工作台，见下）；创造模式「Qz Architect」标签页也有 | 右键打开蓝图档案；物品 tooltip 自带使用说明 |

```
纸 纸 纸
.  指南针 .
.  木棍   .
```

### 捕获一份蓝图

1. 准星指向方块，按捕获键记录起点，聊天栏回显坐标。
2. 准星指向另一角，再按一次捕获键进入预览，聊天栏显示选区尺寸。
3. 预览中再按一次捕获键确认保存；潜行 + 捕获键取消。
4. 确认后弹出命名界面：预填默认名 `Capture yyyy-MM-dd HH:mm:ss UTC`，可改名，也可点「使用默认名」或用 ESC 跳过；名字不得为空、不得含控制字符，UTF-8 编码不超过 64 字节。
5. 保存到 `<游戏目录>/qz_architect/blueprints/`，文件名形如 `capture-<token>.qzbp`（QZBP v2，临时文件 + `ATOMIC_MOVE` 原子落盘），聊天栏回显相对路径。

捕获要求选区内的区块全部已加载；世界或维度变化会清除选区。

### 单人与多人的捕获差异

- 单人（integrated server）：由服务端权威采样，TileEntity NBT 完整。
- 多人服务器：当前只有客户端本地捕获能力，TileEntity NBT 只包含客户端可见数据，聊天栏会明确提示。

### 蓝图档案与放置

- 「打开蓝图放置」进入**本地蓝图档案**：列出本机蓝图目录**直属**与**一层分组子目录**内的 `.qzbp`（分组只做一层、不嵌套；符号链接与 Windows junction 等重解析点不算分组），显示蓝图显示名（读不到头部时回退文件名）与位置（分组内为 `分组/文件名`）；支持**搜索**（文件名 / 显示名 / 分组名，不区分大小写）与**四档排序**（名称 / 尺寸 / 大小 / 时间）。每行提供「重命名」「删除」，行首勾选框配合工具条「删除选中」可**批量删除**（表头勾选框只全选/取消全选当前页），「复制选中」复制出字节等价的副本、留在来源所在分组；「移到分组」把选中项移进指定分组（留空 = 移回根目录，名字不存在则新建，绝不覆盖同名文件）。
- 删除与批量删除都不可恢复，一律二次确认；批量删除逐份尝试，失败份数如实回报（部分失败不会说成完成）。
- 重命名只改蓝图显示名（`BlueprintHeader.name`），不改文件名，也不动蓝图其它内容。
- **放置控制台**提供：位置六向移动（前后左右按触发时的玩家朝向量化到水平四向，上/下保持世界 Y；面板打开期间可直接用 W/S/A/D 前后左右、PageUp/PageDown 上下按键步进，交互与点击一次方向按钮等价，方向按钮保留并标注各自键位）、绕 X/Y/Z 旋转、X/Y/Z 镜像、重置变换、视角偏航/俯仰偏移、「强制覆盖完整 AABB」（开启后 EmptyState 会清除目标方块）与「只放置可放置方块」两个策略开关，以及取消/放置。
- **全域层序**：创建预览可选择世界 X/Y/Z 轴与正/反方向。先完成当前逻辑层的全部有界工作片，再进入下一层；预览与外框一直显示完整投影。方向随创建参数保存，提交后服从既有参数冻结边界；改变方向不改变蓝图总预算。
- **供料与建造分开**：正常供料按完整预算减累计供入（M−S）；动态补料按当前安装需求减容器余额（D−B），无需等待完整预算。两种请求各自显示等待、运行和终态。供料只把材料搬进投影，不写世界、不冻结为已建造；「开始建造」独立受理。来源部分可得会保留实际供入；保存失败撤回本次来源与 S/B 变更。
- **BUILD 流式安装**：每个工作片走 `PREFLIGHT → APPLY → FINALIZE → VERIFY → NOTIFY → RELEASE`，单元首写前消费，失败保留现场且仅退款失败单元到投影内部容器。有限组由本遍历最早遇到的成员拥有，但规范锚点仍先写且只计一次成本；跨层伙伴同片核对和刷新。多个运行在服务端主线程轮转，世界写入仍串行。
- 单人和多人共用服务端信任、归属和限额检查；MOVE/REMOVE 继续保留原有世界搬运/清扫与恢复边界，本阶段没有启用后续纯 MOVE 或统一终结返料。

### 放置模式

| 模式 | 物品 | TileEntity NBT |
|------|------|----------------|
| 创造 | 不消耗 | 完整克隆（含容器内容） |
| 生存 | 独立供料或 BUILD 当前片动态供料进入投影容器，安装单元首写前消费；不足回 `NOT_ENOUGH_ITEMS` | 容器类方块跳过 NBT 恢复（保留新建的空容器），非容器 TE 按 NBT 匹配 |
| 冒险 | 与生存一致 | 与生存一致，并按原版 `canPlayerEdit` 限制，拒绝回 `ADVENTURE_DENIED` |

空气与解析不出物品形态的方块免费放置：不计需求、不消耗、不拒绝。**活塞头不在其列**——`piston_head` / `piston_extension` 在变换阶段即判不可表达（严格模式整体失败、`SKIP_UNPLACEABLE` 逐槽跳过），根本走不到成本解析。

### 服务器解码限额

服务器对收到的 qzbp 做严格结构校验与资源限额，解码失败按原因回 `BLUEPRINT_INVALID`、`BLUEPRINT_TOO_LARGE` 或 `MALFORMED_BLUEPRINT`。

限额的唯一真源是服务端 `config/qz_architect.yaml`（Qz-UILib 配置层，区块 `server`），首次启动自动落一份默认值。18 个键在 YAML 里都是**十进制整数**（`maxQzbpBytes: 16777216`），手改直接写整数即可；旧版本以 NUMBER 落盘留下的浮点形态（`1.6777216E7`、`16.0`）照常读成同一个整数，下一次保存即落成整数形态。取值域校验的真源是本仓 `QzArchitectConfigSchema#range`：

| 键 | 默认值 | 含义 |
|----|--------|------|
| `server.maxQzbpBytes` | 16777216 | qzbp 字节硬上限，解码前快速失败闸 |
| `server.maxNbtDepth` | 16 | TileEntity NBT 嵌套深度上限（上限 512，对齐原版解析器硬深度） |
| `server.maxDimension` | 512 | 蓝图单轴尺寸上限（格） |
| `server.maxCellCount` | 4096 | 蓝图非空单元数量上限 |
| `server.maxStringBytes` | 65536 | 单个字符串字段的 UTF-8 字节上限 |
| `server.maxTotalStringBytes` | 4194304 | 蓝图字符串字节总量上限（4MiB） |
| `server.maxTotalStates` | 65536 | 方块状态总数上限 |
| `server.maxPropertiesPerState` | 64 | 单个方块状态的属性数量上限 |
| `server.maxTotalProperties` | 262144 | 属性总量上限 |
| `server.maxDiscreteYawSteps` | 64 | 离散朝向步数上限 |
| `server.maxTileEntityPayloadBytes` | 1048576 | 单个 TileEntity NBT 压缩载荷字节上限 |
| `server.maxDecompressedTileEntityPayloadBytes` | 4194304 | 单个 TileEntity NBT 解压后字节上限 |
| `server.cellsPerShard` | 64 | 捕获传输的片上界：每片最多承载多少个 16³ cell |
| `server.chunksPerTick` | 8 | 每次服务端 tick 最多新发起几次区块准备（区块加载是同步阻塞的，所以它等于「每 tick 愿意为蓝图作业顿多久」） |
| `server.maxResidentChunks` | 256 | 捕获按供块限额执行；BUILD 普通薄片闭包至多五列，配置低于五时新运行使用至多两列的单格片。片形状和闭包 floor 在本 run 构造时冻结；运行中降低配置不强拆当前片，下一 run 取新值。MOVE/REMOVE 仍按完整足迹持有 |
| `server.chunkLoadTimeoutMillis` | 30000 | 单个区块从「这次作业需要它」到「必须给出结论」的毫秒上限，超时即失败并指出是哪一个区块 |
| `server.chunkLoadRetries` | 3 | 单个区块加载不成后的自动重试次数（首次尝试之外，即最多试 4 次） |
| `server.maxGeneratedChunks` | 2147483647 | 一次捕获最多允许新生成多少个区块（默认不额外设卡；生成过的地形会永久留在世界里） |

YAML 加载失败（语法错误、字段类型写错等）不再中断启动：坏文件先就地改名为 `qz_architect.yaml.broken-<yyyyMMdd-HHmmss>`（同一秒重名自动追加序号），再用默认值重建一份可读 YAML，服务端照常启动，日志首行同时给出失败原因与备份文件绝对路径。只有备份或重建本身失败（例如备份写不出去）才中断启动，异常里同时说明两次失败。文件正常可读时不做任何多余读写（不重写、不备份）。

INTEGER 键被手改坏成非整数值（`maxNbtDepth: 16.5`）或超出 64 位域时，先走**逐键修复**而不是整份重建：只把这些键换成默认值、同文件其它键的手改值原样保留（改前同样备份成 `qz_architect.yaml.broken-<yyyyMMdd-HHmmss>`，日志逐键打印「原值 → 默认值」），再重新加载。语法错误、section 形态写坏等修不了的情形才走上面的整份恢复链。

两条修改途径等效：直接编辑 YAML（重启生效，或不重启用 `/qz_architect config reload` 重读），或用原版指令在线改（改完立即生效）。**18 个键全部立即生效**——限额的运行态真源是内存，适配器每次调用读运行态，不存在「需重启」的键。指令门槛是原版权限等级 4——OP 玩家（ops 条目等级 ≥ 4）、服务端控制台与 RCON 可执行，非 OP 玩家不可执行：

```
/qz_architect config list                      列出 18 个键当前值（可跟 path 前缀过滤）
/qz_architect config get server.maxQzbpBytes   读单个键
/qz_architect config set server.maxQzbpBytes 33554432   写单个键并立即生效
/qz_architect config reload                    从磁盘重读全部键并立即生效
```

18 个键都是整数计数，指令侧只收十进制整数：未知键、非整数（含小数点与科学计数法）、超出取值域一律拒绝并给出中文回执，不会静默失败；写进 YAML 的就是同一个十进制整数。手工编辑 YAML 时直接写十进制整数即可；取值域之外的整数值（例如 `maxNbtDepth: 600`）该键回落内置默认并留一条 WARN 日志（不会变成 0），且不牵连同一文件里其它合法键；小数等非整数值按上面的逐键修复处理；写坏语法等导致整份 YAML 加载失败时走恢复链（备份 + 重建默认）。运行中改坏文件后用 `/qz_architect config reload` 重读时，非整数值会让整份重载失败并保留当前生效值（回执给出原因），不会静默替换成默认值。`maxQzbpBytes` 调到超过 UILib 16MiB 逻辑消息上限时，还需同步放宽 UILib 侧，否则 UILib 会先行拒绝。

### 客户端偏好

放置面板步长、捕获 HUD、界面内 toast 与一次性提示标记都是玩家侧偏好，真源是客户端 `config/qz_architect_client.yaml`（UILib 配置层，区块 `client`），入口是 **Mods 列表 → Qz Architect → Config**。与服务端限额分文件存放：配置页的一次保存会把整份草稿写回它自己的那个文件，两者同文件的话，客户端界面上的一次保存就会重写服务端那份 18 键限额（而限额的写入口只有指令）。

| 键 | 默认值 | 含义 |
|----|--------|------|
| `client.defaultMoveStep` | 1 | 放置面板「移动步长」下次打开时默认选中的档位（格，1..16；档位表 1/8/16 以外的合法值会作为额外一段并入档位表） |
| `client.defaultAngleStep` | 5 | 放置面板「视角步长」下次打开时默认选中的档位（度，1..180） |
| `client.showCaptureHud` | true | 关闭后不显示捕获状态 HUD |
| `client.showToasts` | true | 关闭后放置 / 重命名等反馈回到聊天栏 |
| `client.welcomeShown` | false | 一次性捕获提示是否已经显示过；取消勾选可在下次进入世界时再看一次 |
| `client.maxBlueprintBytes` | 16777216 | 本机愿意发送给服务端的蓝图字节上限；服务端取它与 `server.maxQzbpBytes` 的较小值，并把生效值回发到放置面板 |

客户端偏好的数值键在 YAML 里都是**十进制整数**，手改直接写整数即可；旧版本以 NUMBER 落盘留下的浮点形态（`8.0`、`8.388608E6`）照常读成同一个整数，下一次保存即落成整数形态。读不到 / 越界时该键回落内置默认并留一条 WARN，不牵连同一文件里的其它键，也不中断客户端启动；小数等非整数值先逐键换成默认值（改前备份成 `qz_architect_client.yaml.broken-<yyyyMMdd-HHmmss>`），语法错误等修不了才整份重建。

服务端 18 键不在这个页面里：UILib 配置页的字段没有只读档（每个已声明字段都可编辑并由整份草稿写回），把它放进客户端页面等于在客户端开出第二条限额写入口，联机时客户端也拿不到服务端的生效值。

## 构建与运行

```powershell
./gradlew.bat build          # 完整构建（Windows）
./gradlew.bat runClient      # 客户端实机运行（GTNH 约定任务）
```

- 经仓库自带 wrapper 执行，不使用系统 Gradle。
- 本仓没有配置 git remote，`.github/workflows/` 下的工作流未在本仓实跑；构建结论以本机 `gradlew.bat build` 为准。
- 实机运行与发布动作交用户或 CI 执行。

## 文档导航

- [文档分区与职责分工](docs/README.md)
- [踩坑记录](docs/反馈层/踩坑记录.md)
- [历史报告](docs/历史报告/README.md)
- [协作规范](AGENTS.md)
