package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.item.EntityBoat;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.item.EntityMinecartChest;
import net.minecraft.entity.item.EntityMinecartEmpty;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.entity.item.EntityMinecartHopper;
import net.minecraft.entity.item.EntityMinecartTNT;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.World;

import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 已安装精确替换件的宿主合同；来源owner/train保真保存，装配身份由当前玩家和原模组正常生命周期建立。 */
public final class ForgeRailcraftCarts {
    // 精确版本取FML ModContainer.getVersion()；mcmod.info的数值版不能替代宿主实际的GTNH完整版本。
    static final String RC_VERSION = "9.17.36";
    private static final String RC = "Railcraft", BOTANIA = "Botania", BOTANIA_VERSION = "1.13.42-GTNH";
    private static final String[] SOURCES = { "Boat", "MinecartRideable", "MinecartChest", "MinecartFurnace", "MinecartTNT", "MinecartHopper" };
    private static final Class<?>[] VANILLA = { EntityBoat.class, EntityMinecartEmpty.class, EntityMinecartChest.class,
        EntityMinecartFurnace.class, EntityMinecartTNT.class, EntityMinecartHopper.class };
    private static final String[] REPLACEMENTS = { null, "mods.railcraft.common.carts.EntityCartBasic", "mods.railcraft.common.carts.EntityCartChest",
        "mods.railcraft.common.carts.EntityCartFurnace", "mods.railcraft.common.carts.EntityCartTNT", "net.minecraft.entity.item.EntityMinecartHopper" };
    private static final Set<String> DATA = new HashSet<>(Arrays.asList("owner", "ownerId", "rcTrainHigh", "rcTrainLow", "Botania_FloatTicks"));
    private static volatile Method ownerSetter;
    private static final java.lang.reflect.Field FUEL = field(EntityMinecartFurnace.class, "fuel", "field_94110_c"),
        COOLDOWN = field(EntityMinecartHopper.class, "transferTicker", "field_98044_b");

    private static java.lang.reflect.Field field(Class<?> type, String... names) {
        for (String name : names) try {
            java.lang.reflect.Field field = type.getDeclaredField(name); field.setAccessible(true); return field;
        } catch (NoSuchFieldException missing) { /* 开发名与运行时SRG名共用只读字段合同。 */ }
        return null;
    }

    private static int integer(java.lang.reflect.Field field, Entity entity) throws IOException {
        if (field == null) throw new ForgeBlockContent.HostEncodingGap("矿车默认运行状态字段当前不可访问");
        try { return field.getInt(entity); }
        catch (IllegalAccessException failure) { throw new IOException("读取矿车默认运行状态失败", failure); }
    }

    private ForgeRailcraftCarts() {}

    private static boolean version(String id, String expected) {
        ModContainer mod = Loader.instance().getIndexedModList().get(id);
        return mod != null && expected.equals(mod.getVersion());
    }

    private static boolean railcraft() { return version(RC, RC_VERSION); }
    private static int index(String identity) { return VanillaVehicles.IDENTITIES.indexOf(identity); }

    /** 注册表和精确实现类共同准入；ModuleCore替换四种原版类，漏斗车仍由原版实现承载同样的扩展资料。 */
    public static Class<?> implementation(String identity) throws IOException {
        int at = index(identity);
        if (at < 0) throw new ForgeBlockContent.HostEncodingGap("当前宿主未声明该车辆：" + identity);
        Object registered = EntityList.stringToClassMapping.get(SOURCES[at]);
        String expected = VANILLA[at].getName();
        if (at != 0 && Loader.instance().getIndexedModList().containsKey(RC)) {
            if (!railcraft()) throw new ForgeBlockContent.HostEncodingGap("当前Railcraft车辆版本尚未声明");
            expected = REPLACEMENTS[at];
        }
        if (!(registered instanceof Class<?>) || !expected.equals(((Class<?>) registered).getName()))
            throw new ForgeBlockContent.HostEncodingGap("车辆注册实现不符合已声明宿主合同：" + SOURCES[at]);
        return (Class<?>) registered;
    }

    public static String sourceContract(String source, String sourceClass) {
        if (!railcraft()) return null;
        for (int at = 1; at < REPLACEMENTS.length - 1; at++)
            if (SOURCES[at].equals(source) && REPLACEMENTS[at].equals(sourceClass)
                && EntityList.stringToClassMapping.get(source) instanceof Class<?>
                && sourceClass.equals(((Class<?>) EntityList.stringToClassMapping.get(source)).getName()))
                return VanillaVehicles.IDENTITIES.get(at);
        return null;
    }

    public static boolean explosiveSource(String sourceClass) { return REPLACEMENTS[4].equals(sourceClass); }

    static boolean currentTnt(String sourceClass) { return VanillaVehicles.TNT.equals(sourceContract(SOURCES[4], sourceClass)); }
    static boolean currentTnt(Entity entity) { return currentTnt(entity.getClass().getName())
        && EntityList.stringToClassMapping.get(SOURCES[4]) == entity.getClass(); }

    private static boolean uuid(String value) {
        try { return UUID.fromString(value).toString().equals(value); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    /** TrainUUID也会由单车正常生成；链接、autoLink和timer是另一些字段，未知键即缺口，绝不调用带维护副作用的列车API。 */
    public static boolean data(NBTTagCompound tag) {
        if (!DATA.containsAll(tag.func_150296_c())) return false;
        boolean rc = tag.hasKey("owner") || tag.hasKey("ownerId") || tag.hasKey("rcTrainHigh") || tag.hasKey("rcTrainLow");
        if (rc && !railcraft()) return false;
        if (tag.hasKey("owner") && !tag.hasKey("owner", 8)
            || tag.hasKey("ownerId") && (!tag.hasKey("ownerId", 8) || !uuid(tag.getString("ownerId")))) return false;
        if (tag.hasKey("rcTrainHigh") != tag.hasKey("rcTrainLow")
            || tag.hasKey("rcTrainHigh") && (!tag.hasKey("rcTrainHigh", 4) || !tag.hasKey("rcTrainLow", 4))) return false;
        return !tag.hasKey("Botania_FloatTicks") || version(BOTANIA, BOTANIA_VERSION)
            && tag.hasKey("Botania_FloatTicks", 3) && tag.getInteger("Botania_FloatTicks") == 0;
    }

    public static boolean sourceDefaults(String identity, String sourceClass, NBTTagCompound tag) throws IOException {
        if (!ForgeRailcraftTntPersistence.sourceMarker(sourceClass, tag)) return false;
        if (tag.hasKey("ForgeData") && (!tag.hasKey("ForgeData", 10) || !data(tag.getCompoundTag("ForgeData")))) return false;
        if (VanillaVehicles.BOAT.equals(identity)) return !tag.hasKey("ForgeData");
        NBTTagList motion = tag.getTagList("Motion", 6);
        if (motion.tagCount() != 3) return false;
        for (int axis = 0; axis < 3; axis++) if (motion.func_150309_d(axis) != 0) return false;
        if (explosiveSource(sourceClass)) return railcraft() && tag.hasKey("Primed", 1) && tag.getByte("Primed") == 0
            && tag.hasKey("Fuse", 2) && tag.getShort("Fuse") == 80 && tag.hasKey("blastRadius", 1) && tag.getByte("blastRadius") == 8;
        return true;
    }

    static boolean derivedData(Entity entity, NBTTagCompound tag) throws IOException {
        if (!(entity instanceof EntityMinecart) || !railcraft()) return false;
        for (int at = 1; at < SOURCES.length; at++)
            if (REPLACEMENTS[at].equals(entity.getClass().getName()))
                return entity.getClass() == implementation(VanillaVehicles.IDENTITIES.get(at)) && data(tag);
        return false;
    }

    public static Entity create(World world, String identity) throws IOException {
        try { return (Entity) implementation(identity).getConstructor(World.class).newInstance(world); }
        catch (ReflectiveOperationException failure) { throw new IOException("构造已声明的车辆实现失败：" + identity, failure); }
    }

    static boolean defaults(Entity entity) throws IOException {
        if (entity.ridingEntity != null || entity.riddenByEntity != null || entity.noClip) return false;
        if (entity instanceof EntityMinecart && (entity.motionX != 0 || entity.motionY != 0 || entity.motionZ != 0)) return false;
        if (entity instanceof EntityMinecartFurnace) {
            EntityMinecartFurnace cart = (EntityMinecartFurnace) entity;
            if (integer(FUEL, entity) != 0 || cart.pushX != 0 || cart.pushZ != 0) return false;
        }
        if (entity instanceof EntityMinecartHopper) {
            int cooldown = integer(COOLDOWN, entity);
            if (cooldown != -1 && cooldown != 0) return false;
        }
        if (explosiveSource(entity.getClass().getName())) try {
            Class<?> type = entity.getClass();
            return !(Boolean) type.getMethod("isPrimed").invoke(entity) && ((Integer) type.getMethod("getFuse").invoke(entity)) == 80
                && ((Float) type.getMethod("getBlastRadius").invoke(entity)) == 4F;
        } catch (ReflectiveOperationException failure) { throw new IOException("读取Railcraft默认TNT状态失败", failure); }
        return !(entity instanceof EntityMinecartTNT) || !((EntityMinecartTNT) entity).isIgnited();
    }

    /** 正常CartUtils.placeCart也在spawn前用此公开API写放置玩家；从不复制来源owner或trainUUID。 */
    static void initializeOwner(Entity entity, GameProfile player) throws IOException {
        if (!(entity instanceof EntityMinecart) || !railcraft()) return;
        if (player == null || player.getId() == null || player.getName() == null)
            throw new ForgeBlockContent.HostEncodingGap("Railcraft矿车安装缺少当前已授权玩家身份");
        try {
            if (ownerSetter == null) ownerSetter = Class.forName("mods.railcraft.api.carts.CartTools")
                .getMethod("setCartOwner", EntityMinecart.class, GameProfile.class);
            ownerSetter.invoke(null, entity, player);
        } catch (ReflectiveOperationException failure) { throw new IOException("初始化当前施工玩家的矿车归属失败", failure); }
        if (!ownedBy(entity, player)) throw new IOException("公开CartTools未建立当前施工玩家归属");
    }

    static boolean ownedBy(Entity entity, GameProfile player) throws IOException {
        if (!(entity instanceof EntityMinecart) || !railcraft()) return true;
        NBTTagCompound data = ForgeEntityConstruction.entityData(entity);
        return player != null && data != null && player.getName().equals(data.getString("owner"))
            && player.getId().toString().equals(data.getString("ownerId"));
    }

    /** 原模组写出的radius BYTE8表示live4；read却直接把byte当半径。投影输入BYTE4不带物理marker，来源仍严格校验写8。 */
    public static void encodeDefaults(String identity, NBTTagCompound tag) throws IOException {
        if (VanillaVehicles.TNT.equals(identity) && explosiveSource(implementation(identity).getName())) {
            tag.setByte("Primed", (byte) 0); tag.setShort("Fuse", (short) 80); tag.setByte("blastRadius", (byte) 4);
        } else if (VanillaVehicles.TNT.equals(identity)) tag.setInteger("TNTFuse", -1);
    }
}
