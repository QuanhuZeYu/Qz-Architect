package club.heiqi.qz_architect.content.gregtech;

/** GT 单方块机器独立契约，不把来源 mID 当跨平台身份。
 * machine TEXT 是 GT getMetaName 的注册构造名；facing/main_facing TEXT 使用 down/up/north/south/west/east。
 * work_allowed、auto_output_items、auto_output_fluids、input_from_output_side BOOLEAN 都只在来源明确存在时保存。
 * 两种朝向和工作许可来自 BaseMetaTileEntity/MTEBasicMachine 的实际持久化定义。
 * 特殊槽、覆盖板、流体与运行进度未解释，保留来源，不套入普通库存或可复用机器属性。 */
public final class GregTechContracts {
    public static final String BASIC_MACHINE = "gregtech:basic_machine";
    private GregTechContracts() {}
}
