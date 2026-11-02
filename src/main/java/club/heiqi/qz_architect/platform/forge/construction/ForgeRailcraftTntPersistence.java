package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.common.IExtendedEntityProperties;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityEvent.EntityConstructing;

import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 仅为本次施工明确创建的精确Railcraft TNT管理原生物理编码；外部新车的属性始终惰性。 */
public final class ForgeRailcraftTntPersistence {
    public static final String KEY = "qz_architect:railcraft_tnt_codec";
    private static final String ENCODING = "integer_radius_2_to_6_x2_byte", REJECTED = "qz_architect:railcraft_tnt_codec_unsupported";
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList("version", "railcraft", "encoding"));
    private static boolean registered;

    private ForgeRailcraftTntPersistence() {}

    public static synchronized void initialize() {
        if (registered) return;
        MinecraftForge.EVENT_BUS.register(new ForgeRailcraftTntPersistence());
        registered = true;
    }

    // EventBus的ASM桥直接调用此public类/public方法，不能缩成包内事件类。
    @SubscribeEvent
    public void constructing(EntityConstructing event) {
        if (ForgeRailcraftCarts.currentTnt(event.entity) && event.entity.getExtendedProperties(KEY) == null)
            event.entity.registerExtendedProperties(KEY, new State(event.entity));
    }

    private static NBTTagCompound marker() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("version", 1);
        tag.setString("railcraft", ForgeRailcraftCarts.RC_VERSION);
        tag.setString("encoding", ENCODING);
        return tag;
    }

    /** v1只解释整数半径2至6的原生物理BYTE编码；半径6仍由正式默认状态合同拒绝。 */
    private static boolean physical(NBTTagCompound root) {
        if (!root.hasKey("blastRadius", 1)) return false;
        int radius = root.getByte("blastRadius");
        return radius >= 4 && radius <= 12 && (radius & 1) == 0;
    }

    private static boolean valid(NBTTagCompound root) {
        // codec只解释物理半径；正常点燃后的Primed/Fuse保持原值，施工默认资格由source/live另行严格判断。
        if (root.hasKey(REJECTED) || !root.hasKey(KEY, 10) || !physical(root) || !root.hasKey("Primed", 1)
            || root.getByte("Primed") != 0 && root.getByte("Primed") != 1 || !root.hasKey("Fuse", 2)) return false;
        NBTTagCompound tag = root.getCompoundTag(KEY);
        return FIELDS.equals(tag.func_150296_c()) && tag.hasKey("version", 3) && tag.getInteger("version") == 1
            // 当前宿主仍单独严格准入；v1仅承认已核相同native半径编码的两个历史版本。
            && tag.hasKey("railcraft", 8) && ("9.17.31".equals(tag.getString("railcraft")) || "9.17.36".equals(tag.getString("railcraft")))
            && tag.hasKey("encoding", 8) && ENCODING.equals(tag.getString("encoding"));
    }

    public static boolean sourceMarker(String sourceClass, NBTTagCompound root) {
        return !root.hasKey(REJECTED) && (!root.hasKey(KEY) || ForgeRailcraftCarts.currentTnt(sourceClass) && valid(root));
    }

    static boolean extensions(Entity entity, Map<?, ?> extensions) throws IOException {
        if (extensions.isEmpty()) return true;
        Object property = extensions.get(KEY);
        if (extensions.size() != 1 || property == null || property.getClass() != State.class
            || !ForgeRailcraftCarts.currentTnt(entity)) return false;
        State state = (State) property;
        return state.entity == entity && state.rejectedMarker == null && state.rejectedState == null && (!state.active || radius(entity));
    }

    private static boolean radius(Entity entity) throws IOException {
        try {
            float radius = (Float) entity.getClass().getMethod("getBlastRadius").invoke(entity);
            return Float.isFinite(radius) && radius >= 2F && radius <= 6F && radius == (int) radius;
        } catch (ReflectiveOperationException failure) { throw new IOException("读取受管TNT物理半径失败", failure); }
    }

    /** 仅由Source执行分支在归属和即时用途确认后、正常spawn前调用，观察与prepare不授予管理权限。 */
    static void activate(Entity entity) throws IOException {
        if (!ForgeRailcraftCarts.currentTnt(entity)) return;
        IExtendedEntityProperties property = entity.getExtendedProperties(KEY);
        if (property == null || property.getClass() != State.class || ((State) property).entity != entity
            || ((State) property).rejectedMarker != null || ((State) property).rejectedState != null || !ForgeRailcraftCarts.defaults(entity))
            throw new ForgeBlockContent.HostEncodingGap("新TNT缺少精确惰性持久化属性或默认状态");
        ((State) property).active = true;
    }

    private static final class State implements IExtendedEntityProperties {
        private final Entity entity;
        private boolean active;
        private NBTTagCompound loadedMarker;
        private NBTBase rejectedMarker, rejectedState;

        private State(Entity entity) { this.entity = entity; }

        @Override public void init(Entity entity, World world) {}

        @Override public void saveNBTData(NBTTagCompound root) {
            // Forge先调用属性save，再调用原生write；这里只写marker，让原生照常写物理BYTE8/12。
            if (rejectedMarker != null || rejectedState != null) {
                if (rejectedMarker != null) root.setTag(KEY, rejectedMarker.copy());
                // 原生write可能把错type/奇数重写成合法BYTE；独立保留unsupported事实，原marker值仍逐字保留。
                root.setTag(REJECTED, rejectedState == null ? new net.minecraft.nbt.NBTTagByte((byte) 1) : rejectedState.copy());
            } else if (active) {
                // 已加载marker保留原host版本事实，新施工marker才记录当前宿主。
                root.setTag(KEY, loadedMarker == null ? marker() : loadedMarker.copy());
            }
        }

        @Override public void loadNBTData(NBTTagCompound root) {
            active = false;
            loadedMarker = null;
            rejectedMarker = root.hasKey(KEY) ? root.getTag(KEY).copy() : null;
            rejectedState = root.hasKey(REJECTED) ? root.getTag(REJECTED).copy() : null;
            if (rejectedMarker == null || !ForgeRailcraftCarts.currentTnt(entity) || !valid(root)) return;
            // Forge先调用属性load，再调用原生read；仅输入物理编码转实值，绝不把真实6改回4。
            loadedMarker = (NBTTagCompound) root.getCompoundTag(KEY).copy();
            root.setByte("blastRadius", (byte) (root.getByte("blastRadius") / 2));
            rejectedMarker = null;
            active = true;
        }
    }
}
