package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;

import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 按 GTNH2.9.0 的 GT5 5.09.54.265 BaseMetaTileEntity、CommonMetaTileEntity 与 MTEBasicMachine 语义解释。
 * GT 通过运行时公开接口反射接入；宿主线程确认机器种类与名称，后台解释独立字节。
 * mID/Inventory 等 NBT 字段作为来源保留，机器身份由公开接口确认。
 * Inventory 使用 IntSlot INT，普通箱子使用 Slot BYTE；电池、容器、电路等特殊槽连同原始资料完整保留。
 */
public final class GregTechCapture {

    private static final String BASE = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachine";
    private static final String[] DIRECTIONS = { "down", "up", "north", "south", "west", "east" };

    private GregTechCapture() {}

    /** 宿主线程采集机器身份；具体种类暂缺支持时返回 null。 */
    public static String basicMachineName(TileEntity tile) throws IOException {
        if (tile == null || !inherits(tile.getClass(), BASE)) return null;
        try {
            Object meta = tile.getClass()
                .getMethod("getMetaTileEntity")
                .invoke(tile);
            if (meta == null || !inherits(meta.getClass(), BASIC)) return null;
            String name = (String) meta.getClass()
                .getMethod("getMetaName")
                .invoke(meta);
            if (name == null || name.isEmpty()) return null;
            return name;
        } catch (NoSuchMethodException | IllegalAccessException unavailable) {
            // 公开身份接口缺失时，完整资料交由来源记录保留，mID 按来源字段处理。
            return null;
        } catch (InvocationTargetException e) {
            throw new IOException("读取GT专用快照身份失败", e.getCause());
        }
    }

    /** 正式比较消费公开配置；持久快照仅校验未支持扩展与流体，不作为安装回放数据。 */
    public static SemanticValue observeBasicMachine(TileEntity tile) throws IOException {
        String name = basicMachineName(tile);
        if (name == null) return null;
        try {
            Object meta = tile.getClass()
                .getMethod("getMetaTileEntity")
                .invoke(tile);
            ArrayList<SemanticValue.Property> fields = new ArrayList<>();
            fields.add(SemanticValue.property("machine", SemanticValue.text(name)));
            liveDirection(fields, tile, "getFrontFacing", "facing");
            Object main = meta.getClass().getField("mMainFacing").get(meta);
            int mainDirection = main instanceof Enum ? ((Enum<?>) main).ordinal() : -1;
            if (mainDirection >= 0 && mainDirection < DIRECTIONS.length)
                fields.add(SemanticValue.property("main_facing", SemanticValue.text(DIRECTIONS[mainDirection])));
            fields.add(SemanticValue.property("input_from_output_side", SemanticValue.bool(meta.getClass().getField("mAllowInputFromOutputSide").getBoolean(meta))));
            liveBoolean(fields, tile, "isAllowedToWork", "work_allowed");
            liveBoolean(fields, meta, "doesAutoOutput", "auto_output_items");
            liveBoolean(fields, meta, "doesAutoOutputFluids", "auto_output_fluids");
            fields.add(SemanticValue.property("fluids", SemanticValue.properties()));
            NBTTagCompound facts = new NBTTagCompound();
            tile.writeToNBT(facts);
            String unsupported = club.heiqi.qz_architect.content.gregtech.GregTechMachines.sourceProblem(ForgeSemanticNbt.project(facts));
            if (!unsupported.isEmpty()) fields.add(SemanticValue.property("semantic_gap", SemanticValue.text(unsupported)));
            fields.add(SemanticValue.property("block_entity", SemanticValue.bool(true)));
            fields.add(SemanticValue.property(ForgeSourceInput.COMPLETE, SemanticValue.bool(true)));
            return SemanticValue.properties(fields.toArray(new SemanticValue.Property[0]));
        } catch (ReflectiveOperationException error) {
            throw new IOException("读取GT配置失败", error);
        }
    }

    private static void liveDirection(ArrayList<SemanticValue.Property> fields, Object source, String method,
        String key) throws ReflectiveOperationException {
        Object value;
        try {
            value = source.getClass()
                .getMethod(method)
                .invoke(source);
        } catch (NoSuchMethodException missing) {
            return;
        }
        int direction = value instanceof Number ? ((Number) value).intValue()
            : value instanceof Enum ? ((Enum<?>) value).ordinal() : -1;
        if (direction >= 0 && direction < DIRECTIONS.length)
            fields.add(SemanticValue.property(key, SemanticValue.text(DIRECTIONS[direction])));
    }

    private static void liveBoolean(ArrayList<SemanticValue.Property> fields, Object source, String method, String key)
        throws ReflectiveOperationException {
        try {
            Object value = source.getClass()
                .getMethod(method)
                .invoke(source);
            if (value instanceof Boolean) fields.add(SemanticValue.property(key, SemanticValue.bool((Boolean) value)));
        } catch (NoSuchMethodException missing) {/* 版本未公开该字段时交给宿主能力缺口，保持已观察事实。 */}
    }

    private static boolean inherits(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) if (current.getName()
            .equals(name)) return true;
        return false;
    }

    public static SemanticValue basicMachine(String machineName, byte[] snapshot) throws IOException {
        if (machineName == null || snapshot == null) return null;
        NBTTagCompound tag = NbtSnapshot.decode(snapshot);
        ArrayList<SemanticValue.Property> properties = new ArrayList<>();
        properties.add(SemanticValue.property("machine", SemanticValue.text(machineName)));
        direction(properties, tag, "mFacing", 2, "facing");
        direction(properties, tag, "mMainFacing", 3, "main_facing");
        // BaseMetaTileEntity 将 mWorks 取反后写入；解释为 work_allowed 时再次取反。
        bool(properties, tag, "mWorks", "work_allowed", true);
        // MTEBasicMachine.doesAutoOutput()/doesAutoOutputFluids() 分别直接返回这两个字段。
        bool(properties, tag, "mItemTransfer", "auto_output_items", false);
        bool(properties, tag, "mFluidTransfer", "auto_output_fluids", false);
        bool(properties, tag, "mAllowInputFromOutputSide", "input_from_output_side", false);
        return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0]));
    }

    private static void direction(ArrayList<SemanticValue.Property> out, NBTTagCompound tag, String field, int type,
        String property) {
        if (!tag.hasKey(field, type)) return;
        int direction = type == 2 ? tag.getShort(field) : tag.getInteger(field);
        if (direction >= 0 && direction < DIRECTIONS.length)
            out.add(SemanticValue.property(property, SemanticValue.text(DIRECTIONS[direction])));
    }

    private static void bool(ArrayList<SemanticValue.Property> out, NBTTagCompound tag, String field, String property,
        boolean inverse) {
        if (tag.hasKey(field, 1))
            out.add(SemanticValue.property(property, SemanticValue.bool(tag.getBoolean(field) ^ inverse)));
    }
}
