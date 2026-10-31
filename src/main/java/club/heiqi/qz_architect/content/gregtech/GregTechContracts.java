package club.heiqi.qz_architect.content.gregtech;

/**
 * GT 单方块机器契约以注册构造名表达身份。
 * machine TEXT 是 GT getMetaName 的注册构造名；facing/main_facing TEXT 使用 down/up/north/south/west/east。
 * work_allowed、auto_output_items、auto_output_fluids、input_from_output_side BOOLEAN 都只在来源明确存在时保存。
 * 两种朝向和工作许可来自 BaseMetaTileEntity/MTEBasicMachine 的实际持久化定义。
 * inventory 记录完整整数槽位，fluids 记录带命名流体身份的状态；properties 保留其余独立属性，来源字节仅供保真回填。
 */
public final class GregTechContracts {

    public static final String BASIC_MACHINE = "gregtech:basic_machine";

    private GregTechContracts() {}
}
