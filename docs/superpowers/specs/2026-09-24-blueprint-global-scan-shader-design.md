# Qz-Architect 投影全域逐层扫描与深度着色设计规格

- 日期：2026-09-24
- 范围：Qz-Architect 客户端投影放置预览
- 状态：待用户评审
- 前置：已确认采用“取消投影透视穿透、使用 GLSL 1.20 逐层扫描高亮”的方案 A

## 1. 目标与非目标

本阶段改善投影放置面板中的空间辨识：扫描必须覆盖当前 placement session 的完整有效区域，并沿蓝图变换后的前向轴逐层推进；投影 ghost 必须遵守正常深度关系，使前方投影表面遮挡后方投影表面；扫描高亮使用专用 GLSL 1.20 shader，在兼容环境中提供连续的层带渐变和状态颜色调制。

本阶段不改变服务端放置语义、蓝图数据、变换协议、冲突扫描结果、已放置投影的显示规则或玩家相机投影矩阵；不引入 framebuffer、屏幕空间后处理、全屏 pass、独立渲染线程或新的客户端持久配置。shader 只改善当前 placement ghost 的可视表达。

## 2. 顶层实体与不变量

- PlacementGhostPreview 继续拥有 blueprint、有效 PlacementScope、ghost mesh、冲突读数和分批编译生命周期。
- DirectGlGhostBackend 继续是 cell display list 的唯一绘制适配器；shader 接入不能让 PlacementGhostPreview 绕过 backend 直接操作显示列表。
- BlueprintPreviewRenderer 负责本帧 placement 渲染上下文、扫描参数、shader 生命周期和外层 GL 状态保护。
- 扫描轴始终取当前会话变换后的蓝图前向方向：`transformDirection(StateValue.Direction.NORTH)`。
- 扫描范围以当前有效 RegionBounds 为边界，覆盖前向轴上的全部整数 cell layer；域外 cell 不参与 ghost、扫描高亮或冲突表达。
- 扫描从变换后前向轴的后侧向前侧单向推进，旋转、镜像和 bounds 改变时同步改变轴、方向、起点和层数。
- 扫描相位只在 placement 预览连续可见、未暂停且会话未改变时累计；暂停、退出、世界切换或会话重置会停止或重置相位。
- 投影深度关系由 GPU depth buffer 决定，不依赖 cell 提交顺序，不通过关闭 depth test 或强制深度通过制造透视穿透。
- shader 失效只能降级视觉效果，不能阻止 ghost、冲突层、包围盒或放置操作继续工作。

## 3. 渲染顺序与深度语义

世界原方块先按 Minecraft 原有流程绘制。placement ghost 随后绘制：先以真实纹理/模型几何参与 depth test 和 depth write，之后绘制可见 ghost 着色与状态层，最后绘制扫描高亮、冲突轮廓和 placement 包围盒。每一阶段必须保存并恢复进入前的 GL 状态。

现有 DirectGlGhostBackend 已实现所有可见 cell 的深度预写，但随后使用 GL_GREATER 与 OCCLUDED_ALPHA 绘制被遮挡模型。本次复用深度预写，移除这个透视通道；不能只增加一次 depth test 开关而保留该通道。

ghost 的基础绘制要求如下：

- 开启 `GL_DEPTH_TEST`，使用 `GL_LEQUAL`。
- 正常 ghost 深度预写开启 `GL_DEPTH_MASK`，确保前方投影面遮挡后方投影面。
- 深度预写关闭颜色写入，完成全部可见 cell 后再开启颜色写入；着色阶段关闭深度写入。两个阶段使用相同的几何、纹理镂空判定和 alpha 阈值，扫描调制不得改变镂空判定。
- 保留半透明着色，但仅显示通过深度判定的最近投影表面；不会透过半透明投影观察更后面的投影。冲突轮廓同样接受世界和投影深度遮挡。
- 扫描高亮不清除深度，不改变世界深度，不把被遮挡的后层重新绘制到前层。
- 对半透明 ghost 的显示顺序必须由 backend 的深度预写与可见层绘制维持稳定；如果现有显示列表包含透明面，设计实现应保留当前 alpha test 规则，并以深度结果限制扫描高亮可见范围。
- 包围盒线框和扫描 fallback 几何仍使用独立 GL 状态保护，不套用 ghost shader 的 uniform 或纹理状态。

## 4. 全域逐层扫描模型

扫描参数是一个不可变的本帧上下文，至少包含：

- 变换后的扫描轴方向 `axisDirection`；
- 轴方向对应的世界坐标起点；
- 轴向有效层数；
- 当前层中心或归一化扫描位置；
- 扫描带宽和边缘衰减参数；
- 当前 placement 会话的基础状态颜色。

将片元世界位置投影到扫描轴后，得到其层坐标。shader 用该坐标与当前扫描位置的距离计算高亮权重：当前层中心权重最高，带宽外逐渐衰减；扫描位置跨越整个有效层数后回绕。扫描层应覆盖 cell 边界附近的几何，避免因模型顶点位于层边界而出现断裂。

这里的“层”是一个方块厚度的体素层，不是用于缓存的 CubicCell 分块。各层共用连续推进的扫描位置，扫描动画不表示服务端建造进度。

扫描高亮集成在可见模型着色通道中，不再额外覆盖全域透明平面。内部结构仅在未被前方几何遮挡时可见；全域扫描不意味着透视显示内部。

## 5. GLSL 1.20 shader 契约

新增专用 ghost scan vertex/fragment shader，资源位于 `assets/qz_architect/shaders/`。shader 采用 GLSL 1.20 可用语法，不依赖现代 core profile、compute shader、纹理缓冲或 framebuffer 后处理。

vertex shader 输出片元所需的扫描轴坐标和基础纹理坐标。扫描轴坐标优先由渲染器提供的模型空间/世界空间变换计算，避免依赖不稳定的固定管线内置变量；shader 不改变 Minecraft 当前相机矩阵。

fragment shader 接收并使用：

- 当前扫描轴方向或等价轴投影参数；
- 包围盒轴向起点与长度；
- 当前扫描位置；
- 扫描带宽、边缘平滑度和周期相位；
- ghost 基础颜色、纹理采样结果和状态颜色；
- 当前 ghost 的 alpha/alpha-test 约束。

fragment shader 输出规则：基础 ghost 状态颜色始终保留；扫描带仅增加受控的亮度、色相偏移或 alpha 调制；占用、未知、不支持等状态必须保持可辨识，不能被扫描色完全覆盖。禁止使用会把深度遮挡层重新提升到前景的发光混合方式。

## 6. Shader 管理、降级与资源生命周期

新增客户端 shader 管理组件，负责资源读取、编译、链接、uniform 定位、可用状态和释放。组件不暴露 Minecraft 世界对象，不让 UI 或服务端代码依赖 OpenGL 类型。

初始化或资源重载时：

1. 尝试加载并编译 vertex/fragment shader；
2. 链接 program 并验证必需 attribute/uniform；
3. 任一步骤失败则记录一次可诊断日志，标记 shader 不可用；
4. 当前帧和后续帧使用固定管线 fallback，继续渲染 ghost 与扫描几何。

关闭 placement 会话、切换世界、纹理/资源重载或渲染器释放时，删除 program 和 shader 对象，清空 location 缓存，不能残留当前 program、纹理单元、混合状态或深度状态。所有 glUseProgram、uniform 写入和绘制调用必须位于明确的 try/finally GL 状态边界内。当前 program 必须显式保存和恢复，不能依赖 glPushAttrib，也不能一律恢复为零。删除 GL 对象只能在拥有有效上下文的渲染线程执行；资源重载事件负责失效，随后在渲染线程释放并按需重建。

fallback 保留现有几何扫描面和包围盒线框，但同样遵守正常 depth test；fallback 不能恢复旧的透视穿透行为。shader 不可用只降低扫描渐变质量，不改变深度语义。

## 7. 组件边界与数据流

`BlueprintPreviewRenderer` 在渲染事件中读取当前 placement session 和 bounds，计算扫描上下文，取得 shader 管理器，设置本帧 uniform，并调用 ghost backend 的带上下文绘制入口。

`PlacementGhostPreview` 继续按预算推进冲突扫描和 mesh 编译，向 backend 提供已有的 cell mesh、状态层和 generation；它不持有 shader program，也不负责 GL 全局状态。

`DirectGlGhostBackend` 增加显式 render context 或等价参数入口，用于：

- 使用当前可见 cell 集合绘制深度预写；
- 在固定管线状态层或 shader 状态层绘制模型；
- 绘制不支持、占用、未知等冲突层；
- 保持现有显示列表 generation、frustum 可见性和资源释放机制。

backend 不改变 cell 编译缓存格式，不按扫描层复制显示列表，不为了 shader 引入无限增长的 GPU 缓存。

## 8. 失败语义与性能边界

shader 编译失败、uniform 缺失、program 使用失败或运行时 GL 错误只影响客户端视觉层。必须避免在每帧重复编译或重复打印错误；失败状态在资源重载或显式重试前保持稳定。

扫描参数计算为常量级工作，不遍历 blueprint cell；ghost 的 mesh 编译、冲突扫描和可见 cell 收集继续使用现有时间预算。shader 不增加每个 cell 的 CPU 扫描，也不创建每层一份几何。

shader 的扫描计算必须使用有限的算术和一次纹理采样，避免引入分支遍历或屏幕空间采样。若硬件或驱动无法支持 GLSL 1.20，固定管线 fallback 必须保持可用。

## 9. 验证标准

### 9.1 几何与方向

- 用源码中的正交旋转/镜像组合验证全部 48 种姿态。
- 每种姿态的扫描轴与变换后前向方向一致，扫描平面或 shader 高亮层覆盖完整 RegionBounds。
- 扫描从后侧到前侧单向推进，周期回绕不跳出有效层范围。
- bounds、会话或暂停状态改变后，扫描相位和 uniform 不使用旧会话数据。

### 9.2 深度与状态

- 两个或多个沿视线重叠的 ghost 表面中，前方可见层遮挡后方层。
- 关闭 shader 后仍然保持相同深度语义；不能因 fallback 重新出现透视穿透。
- 正常、占用、未知、不支持四类颜色和轮廓仍可区分。
- 扫描高亮不会覆盖世界方块的深度，也不会把后层绘制到前层。

### 9.3 生命周期与兼容

- shader 资源成功加载时使用 GLSL 扫描效果。
- shader 源码缺失、编译失败、链接失败或 uniform 缺失时自动 fallback，放置面板仍可用。
- 关闭面板、切换世界、资源重载和会话重置后不残留 program、纹理单元或 GL 状态。
- 不运行 `runClient*` 或 `runServer*`；完整 `gradlew.bat build --no-daemon` 必须通过。
- build 不能证明实际驱动能编译 GLSL 或视觉遮挡正确。没有真实 OpenGL 上下文时，shader 编译、实机画面、外部光影兼容性必须标记为未验证，交付时列出手动验收项。

## 10. 范围边界与后续衔接

本规格覆盖客户端 placement ghost 的深度语义、全域逐层扫描模型、GLSL 1.20 着色、固定管线降级、backend 接口和验证标准。

本规格不覆盖 framebuffer 后处理、全屏辉光、正交相机、服务端协议、蓝图格式、放置事务、冲突判定算法或已放置投影的渲染重做。若实现中发现必须修改这些边界，必须暂停并重新评审规格。
