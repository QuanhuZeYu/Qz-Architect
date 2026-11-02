package club.heiqi.qz_architect.content.gregtech;

import java.util.Arrays;
import java.util.List;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 普通单方块机以构造名、朝向和公开配置自足表达；库存独立施工，流体尚无安装工作。 */
public final class GregTechMachines {
    public static final List<String> CONFIGURATION = Arrays.asList("facing", "main_facing", "work_allowed",
        "auto_output_items", "auto_output_fluids", "input_from_output_side");
    private static final List<String> DIRECTIONS = Arrays.asList("down", "up", "north", "south", "west", "east");

    private GregTechMachines() {}

    public static String problem(SemanticValue state) {
        for (String field : state.propertyValues().keySet())
            if (!CONFIGURATION.contains(field) && !Arrays.asList("machine", "inventory", "fluids", "properties",
                "block_entity", "semantic_complete", "semantic_gap", "material_gap", "source").contains(field))
                return "GT含未声明的正式扩展配置：" + field;
        String machine = SemanticFields.text(state, "machine");
        if (machine == null || machine.isEmpty()) return "GT机器缺少命名构造身份";
        for (String key : CONFIGURATION) {
            SemanticValue value = SemanticFields.get(state, key);
            if (value == null) continue;
            if (key.equals("facing") || key.equals("main_facing")) {
                if (value.type != SemanticValue.Type.TEXT || !DIRECTIONS.contains(value.text())) return "GT机器朝向不可表达：" + key;
            } else if (value.type != SemanticValue.Type.BOOLEAN) return "GT机器配置不是BOOLEAN：" + key;
        }
        if (SemanticFields.get(state, "facing") == null) return "GT机器缺少正式输出朝向";
        SemanticValue fluids = SemanticFields.get(state, "fluids");
        if (fluids == null || fluids.type != SemanticValue.Type.PROPERTIES) return "GT机器尚未声明空流体状态";
        if (!fluids.propertyValues().isEmpty()) return "GT机器流体安装尚未支持，保留来源流体";
        return sourceProblem(SemanticFields.get(state, "properties"));
    }

    /** 来源只校验已声明的持久字段；运行量不作为可免费安装资源，未知配置不能借原生默认洗白。 */
    public static String sourceProblem(SemanticValue properties) {
        if (properties == null) return "";
        if (properties.type != SemanticValue.Type.PROPERTIES) return "GT来源属性不是compound";
        for (java.util.Map.Entry<String, SemanticValue> field : properties.propertyValues().entrySet()) {
            String key = field.getKey();
            SemanticValue value = field.getValue();
            if (Arrays.asList("id", "mOwnerName", "mOwnerUuid", "shutDownReasonID").contains(key)) {
                if (value.type != SemanticValue.Type.TEXT) return "GT来源文本类型错误：" + key;
            } else if (Arrays.asList("x", "y", "z", "mID", "nbtVersion", "mMainFacing", "mEUt", "mProgresstime", "mMaxProgresstime").contains(key)) {
                if (value.type != SemanticValue.Type.INT) return "GT来源整数类型错误：" + key;
                if (Arrays.asList("mEUt", "mProgresstime", "mMaxProgresstime").contains(key) && value.bits() != 0)
                    return "GT进行中的配方状态尚未支持";
            } else if (key.equals("mFacing")) {
                if (value.type != SemanticValue.Type.SHORT) return "GT来源mFacing不是SHORT";
            } else if (key.equals("mStoredEnergy") || key.equals("mStoredSteam")) {
                if (value.type != SemanticValue.Type.LONG) return "GT来源能量类型错误：" + key;
            } else if (Arrays.asList("mColor", "mOtherUpgrades", "mLockUpgrade", "mMuffler", "mBatteries", "mLiBatteries",
                "mStrongRedstone", "mInputDisabled", "mOutputDisabled").contains(key)) {
                if (value.type != SemanticValue.Type.BYTE || value.bits() != 0) return "GT未支持的非默认配置或类型：" + key;
            // 过滤与多堆叠由当前施工人的native偏好初始化；只核布尔域，不宣称复制来源偏好。
            } else if (Arrays.asList("mWasShutdown", "mActive", "mWorks", "mRedstone", "mFluidTransfer", "mItemTransfer",
                "mAllowInputFromOutputSide", "mDisableFilter", "mDisableMultiStack").contains(key)) {
                if (value.type != SemanticValue.Type.BYTE || value.bits() != 0 && value.bits() != 1) return "GT来源布尔类型错误：" + key;
            } else if (key.equals("mLightValue")) {
                if (value.type != SemanticValue.Type.BYTE) return "GT来源亮度不是BYTE";
            } else if (key.equals("mRedstoneSided")) {
                if (value.type != SemanticValue.Type.BYTES || value.bytes().length != 6) return "GT来源红石输出形状错误";
            } else if (key.equals("Inventory") || key.equals("gt.covers")) {
                SemanticValue values = SemanticFields.get(value, "values");
                SemanticValue element = SemanticFields.get(value, "element_type");
                if (!"list".equals(SemanticFields.text(value, "qz:nbt_kind")) || value.propertyValues().size() != 3
                    || values == null || values.type != SemanticValue.Type.LIST || element == null || element.type != SemanticValue.Type.INT
                    || element.bits() != 10 && (element.bits() != 0 || !values.list().isEmpty()))
                    return "GT来源列表类型错误：" + key;
                if (key.equals("gt.covers") && !values.list().isEmpty()) return "GT盖板安装尚未支持";
            } else if (Arrays.asList("mFluid", "mOutputFluid", "mFluidOut").contains(key)) {
                if (value.type != SemanticValue.Type.PROPERTIES || !value.propertyValues().isEmpty()) return "GT机器流体安装尚未支持";
            } else if (key.equals("shutDownReason")) {
                if (value.type != SemanticValue.Type.PROPERTIES) return "GT停机原因属性类型错误";
            } else return "GT来源含未声明的扩展配置：" + key;
        }
        return "";
    }

    /** 旧记录未声明的配置维度保持原生默认，现场比较只消费同一已声明维度。 */
    public static SemanticValue observation(SemanticValue observed, SemanticValue target) {
        for (String key : CONFIGURATION)
            if (SemanticFields.get(target, key) == null) observed = SemanticFields.without(observed, key);
        return observed;
    }
}
