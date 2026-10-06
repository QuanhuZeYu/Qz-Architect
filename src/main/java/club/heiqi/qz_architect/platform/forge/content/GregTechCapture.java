package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** GT5 5.09.54.133 的 BaseMetaTileEntity、CommonMetaTileEntity 与 MTEBasicMachine 实际字节码已核实。
 * 可选接入只反射已知公开接口，不引入 GT 编译依赖。宿主线程只采集独立的种类/机器名；后台解释字节。
 * 不根据 mID/Inventory 等 NBT 字段猜测某个未识别来源是否为 GT 机器。
 * Inventory 的 IntSlot INT 与普通箱子的 Slot BYTE 不同，且机器含电池/容器/电路等特殊槽；首轮保留原始资料。
 */
public final class GregTechCapture {
    private static final String BASE = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachine";
    private static final String[] DIRECTIONS = { "down", "up", "north", "south", "west", "east" };
    private GregTechCapture() {}

    /** 必须在宿主线程调用；返回 null 是未支持的具体机器种类。 */
    public static String basicMachineName(TileEntity tile) throws IOException {
        if (tile == null || !inherits(tile.getClass(), BASE)) return null;
        try {
            Object meta = tile.getClass().getMethod("getMetaTileEntity").invoke(tile);
            if (meta == null || !inherits(meta.getClass(), BASIC)) return null;
            String name = (String) meta.getClass().getMethod("getMetaName").invoke(meta);
            if (name == null || name.isEmpty()) return null;
            return name;
        } catch (NoSuchMethodException | IllegalAccessException unavailable) {
            // 可选版本没有已核实的公开身份能力，交由来源记录保留，绝不从 mID 猜稳定身份。
            return null;
        } catch (InvocationTargetException e) {
            throw new IOException("读取GT专用快照身份失败", e.getCause());
        }
    }

    private static boolean inherits(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass())
            if (current.getName().equals(name)) return true;
        return false;
    }

    public static SemanticValue basicMachine(String machineName, byte[] snapshot) throws IOException {
        if (machineName == null || snapshot == null) return null;
        NBTTagCompound tag = NbtSnapshot.decode(snapshot);
        ArrayList<SemanticValue.Property> properties = new ArrayList<>();
        properties.add(SemanticValue.property("machine", SemanticValue.text(machineName)));
        direction(properties, tag, "mFacing", 2, "facing");
        direction(properties, tag, "mMainFacing", 3, "main_facing");
        // BaseMetaTileEntity 保存 !mWorks，读取后还原 mWorks；来源字段不是允许工作的正值。
        bool(properties, tag, "mWorks", "work_allowed", true);
        // MTEBasicMachine.doesAutoOutput()/doesAutoOutputFluids() 分别直接返回这两个字段。
        bool(properties, tag, "mItemTransfer", "auto_output_items", false);
        bool(properties, tag, "mFluidTransfer", "auto_output_fluids", false);
        bool(properties, tag, "mAllowInputFromOutputSide", "input_from_output_side", false);
        return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0]));
    }

    private static void direction(ArrayList<SemanticValue.Property> out, NBTTagCompound tag, String field, int type, String property) {
        if (!tag.hasKey(field, type)) return;
        int direction = type == 2 ? tag.getShort(field) : tag.getInteger(field);
        if (direction >= 0 && direction < DIRECTIONS.length)
            out.add(SemanticValue.property(property, SemanticValue.text(DIRECTIONS[direction])));
    }
    private static void bool(ArrayList<SemanticValue.Property> out, NBTTagCompound tag, String field, String property, boolean inverse) {
        if (tag.hasKey(field, 1)) out.add(SemanticValue.property(property, SemanticValue.bool(tag.getBoolean(field) ^ inverse)));
    }
}
