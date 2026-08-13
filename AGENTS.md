# Qz Architect 协作规范

回答、审查结论和交付说明优先使用中文；代码标识符、命令、路径、协议字段及行业术语保留原文。

## 项目边界

- 本仓库是独立的 Minecraft 1.7.10 Forge/GTNH Mod 工程，根目录为 `D:\Code\MC\Qz-Architect`。
- 依赖方向固定为 `Qz-Architect -> Qz-UILib`，不建立反向依赖。
- 基线：Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-2；开发 JDK 25，`enableModernJavaSyntax = jabel`，产物保持 Java 8 bytecode。
- UILib 开发坐标只通过 JitPack `com.github.QuanhuZeYu:Qz-UILib:4.6.2:dev` 接入，使用 `devOnlyNonPublishable` 和 `transitive = false`；不 shadow、relocate 或打进包内。

## Side 与类加载

- `CommonProxy` 及 common/server 公共 API 不得导入 `net.minecraft.client`、`org.lwjgl`、GL 或 UILib 类型。
- 客户端专属实现只能从 `ClientProxy` 或 client-only 边界（`@SideOnly(Side.CLIENT)`）进入；dedicated server 类加载路径不得触发客户端初始化。
- Architect 保持 `usesMixins=false`；AT、Coremod、ASM 与渲染注入关闭，需要时另立任务并重新评估。

## 命令与验证

- agent 外部命令统一通过 `python scripts/run-agent-command.py -- <executable> <args...>` 执行；复杂逻辑先写成可审计脚本，禁止命令字符串拼接和 `shell=True`。
- 本地仅授权执行 `compileJava`、`compileTestJava` 等 source-set 编译；JUnit、打包、游戏运行、CI、发布、tag、push 由用户或 CI 执行。
- 证据按静态、编译、测试、制品与运行态分层，未执行项不得写成通过。

## Git 与交付

- 代码改动通过编译后才作为可交付增量；本地 commit、分支发布和远端操作由用户明确决定，不自动提交。
- 破坏工作树内容的 Git 操作先取得用户确认。
- 修改本文件、公共兼容承诺或版本/发布策略前取得用户确认。

## 踩坑

- 重要踩坑记录在 `docs/踩坑记录.md`，踩坑后及时补记。
