# 独立核心与 GTNH 蓝图适配

Qz-Architect 保留蓝图语义、流式捕获与施工调度、实例与材料合同，以及通用二进制／PNG存储。核心不依赖 Minecraft、Forge、NBT、UILib 或具体内容模组。通用空间状态和库存施工属于核心语义；内容身份、宿主数值编码及具体安装规则归适配器。

## 仓库归属

- `D:/Code/MC/Qz工作站/projects/Qz-Architect`：纯 Java 核心，独立 Maven 产物。
- `D:/Code/MC/Qz工作站/projects/Qz-Architect-Minecraft`：Minecraft 1.7.10／Forge 宿主、原版内容、客户端与 UILib 工作台，沿用主 Mod 身份 `qz_architect`。
- `D:/Code/MC/Qz工作站/projects/Qz-Architect-GTNH`：GTNH 2.9.0 内容适配，独立 Mod 身份 `qz_architect_gtnh`；迁入现有 GregTech、MalisisDoors、EtFuturum 与 Railcraft 规则；Botania 沿用开发运行依赖身份。

自有代码统一 MIT。构建使用 JDK25，生产制品保留 Java8 bytecode；桌面入口保留 Java21。各仓独立 Git 与构建，经明确版本的 Maven 制品消费上游，保留现有 UILib 依赖选择。Minecraft依赖核心；GTNH依赖核心与Minecraft公开宿主接口。核心及宿主均不反向依赖GTNH。

## 注册与生命周期

核心保留 ContentRegistry 的职责、精确身份、provider／replaces、revision和不可变快照。语义扩展通过核心服务发现注册；GTNH纯语义模块不依赖目标Mod是否安装，缺模组仍能解释蓝图。宿主扩展由Minecraft生命周期发现并装配，向捕获、宿主编码、材料、施工和外观各自已有入口贡献能力。第三方检测、版本约束与反射只归GTNH。客户端能力只在客户端阶段加载。

宿主统一消费扩展结果，不保留GT、Malisis等专用分支。公共扩展按职责内聚，复用既有语义、安装回执、批量更新、外观网格及UILib能力。注册冲突和非预期初始化错误附带提供者上下文上抛。目标缺席或能力不足沿既有缺口反馈。

## 数据与验收

保留现有包名中不需要更名的公开类型、主Mod身份、蓝图记录身份、PNG格式和存档布局。通用能力迁入核心时保留记录字段和合同字符串；现有适配规则迁仓先保持行为，再按实际NH内容专题补足能力。此阶段建立分仓及现有适配的可独立消费链，不宣称覆盖NH全部内容。

按核心→Minecraft→GTNH顺序构建并独立审查。核对核心制品不含宿主或第三方适配；GTNH语义模块在没有Minecraft和目标Mod的classpath中可以装载；Minecraft宿主在不装GTNH适配时仍完成原版装配。当前游戏组合的实机验证与提交独立跟踪，旧版实机结果不替代新制品结果。
