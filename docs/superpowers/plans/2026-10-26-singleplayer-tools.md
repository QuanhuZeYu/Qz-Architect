# 单人工具实施计划

目标：跑通捕获、单库浏览与蓝图实例放置，建造暂缓。
架构：SingleplayerSession 通过宿主队列衔接客户端与内置服务器；复用捕获流水线、PNG 库和现有预览后端。
开发模式：runtime-driven-development；不编写测试。
Spec：[单人工具闭环](../specs/2026-10-26-singleplayer-tools-design.md)。

硬约束：保留 Minecraft 1.7.10 Forge／GTNH 构建基线、Java 8 bytecode 与现有依赖；核心不依赖 Minecraft、Forge、GL、UILib 类型；UI 复用 UILib scene、Signal、PaintCommand 与通用控件；不编写测试代码。

- [x] 单人服务（runtime-driven-development）：新增 core/tool/SingleplayerSession；重做 ServerRuntime、CommonProxy 和实例保存；公共接口为 capture、library、place、remove 及不可变实例／捕获快照，文件路径由单一 libraryRoot 提供。服务器宿主读写世界，后台读写文件；停机使会话失效。
- [x] 配套工具（runtime-driven-development）：重做 ToolController、工具 UI、ClientRuntime 的实例取得与 ClientProxy；仅注册捕获和浏览工具，复用 CaptureDraftEditor、PanelStyle 与预览资源生命周期。删除旧双库／网络／管理 UI 配套。
- [ ] 清理与验收（runtime-driven-development）：删除被替代规格与失效引用，更新使用说明；核对源码引用，完整 build；授权实机启动后验证目标场景，由主控汇总实际构建与实机验证范围；通过必需检查后本地提交。

Review Focus：关闭或换世界时在途结果不能复活旧页面；列表按页读取且可搜索到后页；世界实例仅预览、不装配建造；正文不把 build 通过写成实机通过。
