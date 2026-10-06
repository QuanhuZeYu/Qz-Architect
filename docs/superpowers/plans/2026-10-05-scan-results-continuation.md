# 扫描结果与材料页实施计划

目标：按用户继续规格与多留日志的授权，把已完成扫描账本接到正式材料页，显示真实四类结果、需求和问题原因。

架构：复用现实例通道、共享 worker/mailbox、ScanLedger.Reader；core ScanResults 只表达只读事实，协议有界分页，UI沿HTML结构复用UILib。开发模式runtime-driven-development，不新增测试源码或模拟游戏；构建、源码评审不代表实机通过。

Spec：既有construction-design第3节、client-ui-requirements材料页、job-recovery设计。普通和附加/实体结果按账本真实值表达；计数为结果行，需求数量非库存，创造实例nullablematerial合法。只读完成账本是本增量范围，扫描中逐步发布、材料容器及实际恢复仍按后续依赖推进。

- [x] 核对现完成账本、协议、材料页实际缺口；确定ScanResults.Page/Row与scanResults/detachScanResults接口。
- [x] backend：sharedworker全流校验后输出最多16行、24KiB结果；artifact用实际scanjobUUID；host回投核连接、实例、当前artifact、请求用途，取消只解除结果用途。
- [x] UI：材料tab主动查询、分类切换、分页、刷新；展示四计数、位置/部分/原因/nullable需求；切页/闭屏解除回调与旧请求，保试调signals，明确RUNNING/UNAVAILABLE/STALE/FAILED。
- [x] 日志：工具/实例requestidentity关联begin/result/reject/late/disconnect与elapsed；scanstart/stop/complete分类聚合；UIopen/close/tab/动作日志，不逐格逐帧，不完整NBT或本地path，不新日志框架。
- [x] 完整build及Checkstyle通过，集中源码评审未发现Critical/Important；真实PNG/扫描账本/网络包生产探针通过跨页、筛选、解除用途及损坏尾部拒绝。构建与源码评审不代表游戏运行态通过。

本地提交、精确HEAD构建和指定Prism备份部署以本地交付记录为准。游戏由用户启动，小选区扫描后核四类页、翻页/刷新/关页/重扫和日志关联。材料容器、库存汇总与实际建造继续按后续依赖推进，不以本页增量代表全规格完成。
