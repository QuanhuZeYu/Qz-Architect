# 投影全域逐层扫描与深度着色实施计划

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤用复选框（`- [ ]`）语法跟踪。

**目标：** 让 placement ghost 按真实深度关系显示，并使用 GLSL 1.20 对完整蓝图域进行逐层扫描高亮。

**架构：** 保持 `PlacementGhostPreview` 负责 mesh、冲突和预算推进，保持 `DirectGlGhostBackend` 作为 cell display list 的唯一绘制适配器；由客户端渲染器提供不可变扫描上下文，由独立 shader 管理器负责 GLSL 生命周期。ghost 深度预写继续作为遮挡基础，移除 `GL_GREATER` 透视通道；shader 不可用时使用相同深度语义的固定管线扫描几何。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、Java 25/Jabel（Java 8 字节码）、LWJGL OpenGL 2.0、GLSL 1.20、Gradle、JUnit/Hamcrest。

**Spec：** `docs/superpowers/specs/2026-09-24-blueprint-global-scan-shader-design.md`

## Global Constraints

- 扫描轴必须是 `session.getTransform().transformDirection(StateValue.Direction.NORTH)`。
- 扫描域必须是当前有效 `RegionBounds`，按前向轴的每个整数 cell layer 从后侧向前侧推进。
- ghost 必须使用 `GL_DEPTH_TEST`、`GL_LEQUAL` 和深度写入；不得恢复 `GL_GREATER` 透视穿透。
- shader 使用 GLSL 1.20；不引入 framebuffer、全屏后处理、独立渲染线程或新的客户端持久配置。
- shader 失败只能降级视觉效果，不能阻止 ghost、冲突层、包围盒或放置操作。
- `PlacementGhostPreview` 不直接持有 shader program 或 GL 全局状态。
- 所有 GL 状态必须有明确的保存/恢复边界；shader program 只能在有效渲染上下文的渲染线程释放。
- 不修改服务端放置语义、蓝图格式、变换协议、冲突判定和已放置投影显示规则。
- 不运行 `runClient*` 或 `runServer*`。
- 完整验证命令为 `gradlew.bat build --no-daemon` 和 `git diff --check`。
- 任务文件、注释、提交说明和交付说明使用中文；本轮无对应 issue 时在提交正文明确说明。

## Review Focus

- 前后重叠 ghost：前方可见表面必须遮挡后方表面；固定管线 fallback 不能恢复透视穿透。对应任务 3 的深度状态测试和任务 5 的 fallback 检查。
- 48 种旋转/镜像姿态：扫描轴、推进方向和层数必须与变换后的前向轴一致。对应任务 1 的纯数学测试和任务 4 的 renderer 参数测试。
- 半透明模型与 alpha 镂空：深度预写和着色阶段必须使用一致的 alpha-test 规则，扫描调制不得改变镂空面。对应任务 3 的状态/材质测试和任务 5 的资源检查。
- shader 编译、链接或 uniform 缺失：必须只禁用 shader 并继续绘制 ghost。对应任务 2 的 manager 单元测试和任务 5 的降级集成测试。
- 资源重载、切换世界和关闭会话：不能遗留 program、纹理单元或 GL 状态。对应任务 2 的生命周期测试和任务 5 的 renderer 清理测试。

---

### 任务 1：定义扫描上下文与方向计算

**文件：**
- 新建：`src/main/java/club/heiqi/qz_architect/client/render/PlacementScanContext.java`
- 修改：`src/main/java/club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java`
- 测试：`src/test/java/club/heiqi/qz_architect/client/render/PlacementScanContextTest.java`

**接口：**
- 消费：`ClientPlacementSession.getTransform()`、`ClientPlacementSession.getBounds()`、`StateValue.Direction`、`RegionBounds`。
- 产出：不可变 `PlacementScanContext`；静态工厂 `PlacementScanContext.from(ClientPlacementSession session)`；访问器 `axisDirection()`、`axisStart()`、`axisLength()`、`layerCount()`、`normalizedPosition(long elapsedNanos, long periodNanos)`。

- [ ] **步骤 1：编写方向、层数和周期测试。** 测试所有 48 种正交旋转/镜像姿态，验证 `axisDirection` 与 `transformDirection(NORTH)` 相同；测试正向和反向轴的起点、整数层数、完整域覆盖；测试周期相位对负方向也只返回 `[0, 1)`。
- [ ] **步骤 2：运行测试确认新类型尚未存在。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementScanContextTest --no-daemon`

预期：编译失败，提示测试引用的类型尚未定义。

- [ ] **步骤 3：实现不可变扫描上下文。** 从 `RegionBounds` 推导三个轴的尺寸，按 `axisDirection` 选择轴和后侧起点；使用长整数或双精度保存归一化计算，拒绝零/负周期；不遍历 blueprint cell。
- [ ] **步骤 4：把渲染器现有扫描时钟改为使用上下文。** 会话、bounds、暂停和可见性变化时重建或清空上下文；保持连续可见帧累计规则。
- [ ] **步骤 5：运行定向测试确认通过。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementScanContextTest --no-daemon`

预期：所有方向、层数和相位测试通过。

- [ ] **步骤 6：Commit。**

提交：`git add src/main/java/club/heiqi/qz_architect/client/render/PlacementScanContext.java src/main/java/club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java src/test/java/club/heiqi/qz_architect/client/render/PlacementScanContextTest.java && git commit -m "实现投影全域扫描上下文"`

---

### 任务 2：实现 GLSL 1.20 shader 管理器与资源

**文件：**
- 新建：`src/main/java/club/heiqi/qz_architect/client/render/PlacementGhostShader.java`
- 新建：`src/main/resources/assets/qz_architect/shaders/placement_ghost.vert`
- 新建：`src/main/resources/assets/qz_architect/shaders/placement_ghost.frag`
- 测试：`src/test/java/club/heiqi/qz_architect/client/render/PlacementGhostShaderTest.java`

**接口：**
- 消费：`PlacementScanContext`、Minecraft resource manager、LWJGL `GL20`。
- 产出：`PlacementGhostShader.tryCreate(ResourceManager)`、`isUsable()`、`begin(PlacementScanContext, float[] baseColor, int atlasTexture)`、`end()`、`release()`；失败状态与失败原因的只读访问器。

- [ ] **步骤 1：编写资源和失败状态测试。** 测试 shader 源码包含 GLSL 1.20 版本声明、必需 uniform 名称和 alpha-test 分支；测试缺失资源、编译失败和链接失败统一返回不可用对象，不抛出到 placement 主流程。
- [ ] **步骤 2：运行定向测试确认失败。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementGhostShaderTest --no-daemon`

预期：编译失败，提示 shader manager 和资源契约尚未实现。

- [ ] **步骤 3：实现资源读取、编译、链接和 location 缓存。** 使用 GLSL 1.20 语法与 OpenGL 2.0 可用 uniform；初始化、链接和必需 location 校验各自捕获失败；同一失败生命周期只记录一次诊断日志。
- [ ] **步骤 4：实现 uniform 写入和 GL 状态边界。** `begin` 保存当前 program、活动纹理单元和纹理绑定，写入轴向起点、轴向长度、扫描位置、带宽、颜色与纹理 sampler；`end` 在 finally 路径恢复状态；不修改投影矩阵。
- [ ] **步骤 5：实现 shader 源码。** vertex shader 输出扫描轴所需的空间坐标和纹理坐标；fragment shader保留基础状态颜色，按片元轴向距离计算平滑扫描权重，扫描调制不改变 alpha-test 判定；不做 framebuffer 采样或屏幕空间采样。
- [ ] **步骤 6：运行定向测试和资源检查。** 无真实 OpenGL 上下文时只验证资源文本、失败隔离和生命周期状态，不把 shader 驱动编译或画面效果写成自动通过。

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementGhostShaderTest --no-daemon`

预期：资源契约和失败隔离测试通过。

- [ ] **步骤 7：Commit。**

提交：`git add src/main/java/club/heiqi/qz_architect/client/render/PlacementGhostShader.java src/main/resources/assets/qz_architect/shaders/placement_ghost.vert src/main/resources/assets/qz_architect/shaders/placement_ghost.frag src/test/java/club/heiqi/qz_architect/client/render/PlacementGhostShaderTest.java && git commit -m "增加投影扫描 GLSL 着色器"`

---

### 任务 3：重构 ghost backend 的深度绘制通道

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackend.java`
- 修改：`src/main/java/club/heiqi/qz_architect/client/placement/PlacementGhostPreview.java`
- 测试：`src/test/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackendTest.java`

**接口：**
- 消费：任务 1 的 `PlacementScanContext`、任务 2 的 `PlacementGhostShader`、现有 cell display list 和 conflict generation。
- 产出：`DirectGlGhostBackend.render(GhostRenderContext context)`；`GhostRenderContext` 包含 atlas、render origin、force、generation、可选 shader 和扫描上下文；不改变 mesh 编译和 generation 失效接口。

- [ ] **步骤 1：编写 depth channel 测试。** 使用 GL 状态 seam 验证绘制阶段开启 depth test、使用 `GL_LEQUAL`、深度写入关闭透视通道；测试源码/调用记录中不再出现 `GL_GREATER` 或 `OCCLUDED_ALPHA`。
- [ ] **步骤 2：运行定向测试确认失败。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.DirectGlGhostBackendTest --no-daemon`

预期：新 render context 和状态断言尚未存在，测试失败。

- [ ] **步骤 3：实现两阶段绘制。** 第一阶段绘制支持的、未占用的 ghost geometry 作为深度预写；第二阶段绘制颜色、纹理、unsupported、occupied、unknown 状态层；所有阶段使用同一 alpha-test 纹理规则。
- [ ] **步骤 4：移除遮挡透视层。** 删除 `GL_GREATER`、`OCCLUDED_ALPHA` 和“被遮挡模型仍绘制”的分支；保留 frustum 收集、display list generation、纹理绑定和资源释放。
- [ ] **步骤 5：接入 shader/fallback 选择。** shader 可用时在第二阶段包裹模型颜色绘制；不可用时绘制固定管线颜色和几何扫描 fallback；两条路径都不清除深度、不强制通过深度测试。
- [ ] **步骤 6：运行定向测试确认通过。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.DirectGlGhostBackendTest --no-daemon`

预期：深度状态、透视通道移除和 fallback 测试通过。

- [ ] **步骤 7：Commit。**

提交：`git add src/main/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackend.java src/main/java/club/heiqi/qz_architect/client/placement/PlacementGhostPreview.java src/test/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackendTest.java && git commit -m "修正投影 ghost 深度遮挡"`

---

### 任务 4：把全域扫描 shader 接入世界渲染

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java`
- 修改：`src/main/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackend.java`
- 测试：`src/test/java/club/heiqi/qz_architect/client/render/PlacementScanContextTest.java`（补充渲染输入边界）

**接口：**
- 消费：任务 1 的 `PlacementScanContext`、任务 2 的 shader 生命周期、任务 3 的 `GhostRenderContext`。
- 产出：placement render 每帧使用一个与当前 session/bounds 一致的扫描上下文；渲染退出、世界切换、资源重载和会话重置释放或失效 shader。

- [ ] **步骤 1：编写接入边界测试。** 测试不存在 world/player、无 bounds、placement session 改变、暂停和连续可见帧时，传给 shader 的上下文分别为空、重置或递增；测试不把 capture shell 和 placed projection 传入 ghost shader。
- [ ] **步骤 2：运行定向测试确认失败。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementScanContextTest --no-daemon`

预期：renderer 尚未暴露这些边界，测试失败。

- [ ] **步骤 3：在 renderer 中统一准备本帧上下文。** 保持现有 placement/capture 分支，只有 placement ghost 取得 shader 和扫描 uniform；使用现有 `System.nanoTime()` 累计规则，不用 tick 时间补播暂停段。
- [ ] **步骤 4：按固定顺序绘制。** 先调用 backend 深度预写，再调用 shader/fixed pipeline 状态层，再绘制扫描 fallback、冲突轮廓和 placement 包围盒；每段使用 attrib/client attrib/matrix 状态保护。
- [ ] **步骤 5：实现生命周期失效。** 会话退出、世界切换、纹理资源重载和 shader 失败时清空运行态引用；真正 GL 对象释放安排在渲染线程有效上下文中。
- [ ] **步骤 6：运行定向测试确认通过。**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.client.render.PlacementScanContextTest --no-daemon`

预期：上下文边界和生命周期测试通过。

- [ ] **步骤 7：Commit。**

提交：`git add src/main/java/club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java src/main/java/club/heiqi/qz_architect/client/render/DirectGlGhostBackend.java src/test/java/club/heiqi/qz_architect/client/render/PlacementScanContextTest.java && git commit -m "接入投影全域扫描着色"`

---

### 任务 5：补齐资源、降级路径和最终验证

**文件：**
- 修改：`src/main/resources/assets/qz_architect/lang/zh_CN.lang`
- 修改：`src/main/resources/assets/qz_architect/lang/en_US.lang`
- 修改：与 shader 失败日志相关的客户端资源或测试文件（仅在任务 2/4 已确定实际路径后修改）
- 测试：任务 1–4 的现有测试集

**接口：**
- 消费：任务 1–4 的公开接口和 shader 资源。
- 产出：可诊断但不打扰用户的 shader fallback 行为，完整构建证据和手动验收清单；不新增用户配置。

- [ ] **步骤 1：检查资源包内容。** 确认两份 shader 资源进入构建产物，并确认中英文资源没有引用不存在的配置键。
- [ ] **步骤 2：运行全量 build。**

运行：`gradlew.bat build --no-daemon`

预期：编译、checkstyle、测试和 assemble 均通过；不运行客户端或服务端。

- [ ] **步骤 3：运行差异检查。**

运行：`git diff --check`

预期：无空白错误。

- [ ] **步骤 4：按规格逐条审查。** 检查 48 种姿态、完整 RegionBounds、深度遮挡、shader fallback、资源重载和 GL 状态恢复；记录无法由 build 验证的真实驱动编译与画面行为。
- [ ] **步骤 5：请求独立代码审查。** 提供渲染顺序、深度语义、GLSL 资源、失败降级和未验证手动项，修复审查发现后重新运行完整 build。
- [ ] **步骤 6：完成本地增量提交。** 只暂存本计划相关代码、shader、资源和测试；提交说明使用中文，并明确本轮无对应 issue；不 push、tag 或 release。

## 交付验收

- 完整 build 成功且测试失败数为零。
- placement ghost 不再通过 `GL_GREATER` 透视穿透。
- 全域扫描沿所有旋转/镜像后的前向轴逐层推进。
- GLSL 1.20 可用时提供扫描层渐变；不可用时固定管线仍保持深度遮挡与可操作性。
- 未运行客户端/服务端；真实驱动 shader 编译、实机遮挡和视觉效果作为待手动验收项单独报告。
