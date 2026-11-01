package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.function.BooleanSupplier;

import net.minecraft.entity.Entity;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import club.heiqi.qz_architect.content.etfuturum.EtFuturumBoats;
import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeEtFuturumBoatInput;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 精确版本的内生空座位属于一艘船；两次宿主受理共享一次计费，部分副作用反馈UNKNOWN。 */
public final class ForgeEtFuturumBoatHost {
    public static final String VERSION = "2.6.60-GTNH", BOAT_ID = "etfuturum.new_boat", SEAT_ID = "etfuturum.new_boat_seat",
        BOAT_CLASS = "ganymedes01.etfuturum.entities.EntityNewBoat", SEAT_CLASS = "ganymedes01.etfuturum.entities.EntityNewBoatSeat";
    private static volatile Api known;

    private static final class Api {
        final Class<?> boat, seat, config;
        final Method getSeat, setSeat, getBoat, setBoat, getType;
        final Field domain, boatUUID, name;
        Api() throws ReflectiveOperationException {
            boat = Class.forName(BOAT_CLASS); seat = Class.forName(SEAT_CLASS);
            config = Class.forName("ganymedes01.etfuturum.configuration.configs.ConfigBlocksItems");
            getSeat = boat.getMethod("getSeat"); setSeat = boat.getMethod("setSeat", seat);
            getBoat = seat.getMethod("getBoat"); setBoat = seat.getMethod("setBoat", boat); getType = boat.getMethod("getBoatType");
            domain = boat.getDeclaredField("resourceDomain"); boatUUID = seat.getDeclaredField("boatUUID"); name = boat.getDeclaredField("entityName");
            domain.setAccessible(true); boatUUID.setAccessible(true); name.setAccessible(true);
        }
        boolean enabled(String field) throws ReflectiveOperationException { return config.getField(field).getBoolean(null); }
    }

    private static Api api() throws IOException {
        if (known == null) try { known = new Api(); }
        catch (ReflectiveOperationException failure) { throw new IOException("Et Futurum船宿主接口不符合已声明版本", failure); }
        return known;
    }

    private static boolean version() {
        ModContainer mod = Loader.instance().getIndexedModList().get("etfuturum");
        return mod != null && VERSION.equals(mod.getVersion());
    }

    public static boolean accepts(Target target) { return target != null && target.interpretation != null && EtFuturumBoats.BOAT.equals(target.interpretation.identity); }
    public static boolean boat(Entity entity) { return entity != null && BOAT_CLASS.equals(entity.getClass().getName()); }
    private static boolean seat(Entity entity) { return entity != null && SEAT_CLASS.equals(entity.getClass().getName()); }

    public static String installationProblem() throws IOException {
        if (!version()) return "当前宿主未提供已声明版本的Et Futurum双座船";
        try {
            Api host = api();
            return host.enabled("enableNewBoats") && host.enabled("replaceOldBoats") && host.enabled("newBoatPassengerSeat") ? ""
                : "Et Futurum船当前配置未声明原版船物品对应的空双座安装";
        } catch (ReflectiveOperationException failure) { throw new IOException("读取Et Futurum船配置失败", failure); }
    }

    public static String nativeProblem() throws IOException {
        if (!Loader.isModLoaded("etfuturum")) return "";
        if (!version()) return "当前Et Futurum版本的原版船替换行为尚未声明";
        try { return api().enabled("enableNewBoats") && api().enabled("replaceOldBoats")
            ? "当前宿主将原版Boat替换为双座船，请重新捕获为专属船目标" : ""; }
        catch (ReflectiveOperationException failure) { throw new IOException("读取原版船替换配置失败", failure); }
    }

    public static java.util.List<Material> materials() throws IOException {
        String problem = installationProblem();
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        club.heiqi.qz_architect.core.instance.MaterialContainer.Key key = ForgeStoredItems.key(new ItemStack(Items.boat, 1));
        if (key == null || !"minecraft:boat".equals(key.identity) || ForgeStoredItems.restore(key, 1) == null)
            throw new ForgeBlockContent.HostEncodingGap("当前双座船成品物品无法精确恢复");
        return Collections.singletonList(new Material(key.identity, key.damage, 1, key.tag()));
    }

    public static Entity create(WorldServer world, Target target) throws IOException {
        String problem = installationProblem(); if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        try {
            Entity owner = (Entity) api().boat.getConstructor(World.class).newInstance(world);
            double[] point = EntityPose.position(SemanticFields.get(target.interpretation.state, "pose"));
            if (point[0] < -30000000 || point[0] >= 30000000 || point[2] < -30000000 || point[2] >= 30000000
                || point[1] < 0 || point[1] >= world.getHeight()) throw new ForgeBlockContent.HostEncodingGap("双座船目标超出宿主坐标范围");
            owner.rotationYaw = VanillaVehicles.heading(SemanticFields.get(target.interpretation.state, "pose")); owner.rotationPitch = 0;
            // NewBoat的默认yOffset为0，setPosition直接使用目标pose；不套原版Boat的位置构造器偏移。
            owner.setPosition(point[0], point[1], point[2]);
            return owner;
        } catch (ReflectiveOperationException failure) { throw new IOException("构造Et Futurum船失败", failure); }
    }

    private static Entity child(Entity owner) throws IOException {
        try { return (Entity) api().getSeat.invoke(owner); }
        catch (ReflectiveOperationException failure) { throw new IOException("读取双座船派生座位失败", failure); }
    }

    private static boolean empty(Entity entity) throws IOException {
        return entity != null && !entity.isDead && entity.ridingEntity == null && entity.riddenByEntity == null
            && ForgeEntityConstruction.normalBehavior(entity, seat(entity));
    }

    public static boolean pair(Entity owner, Entity child) throws IOException {
        if (!boat(owner) || !seat(child) || !installationProblem().isEmpty()
            || !empty(owner) || !empty(child) || owner.worldObj != child.worldObj
            || owner.getUniqueID().equals(child.getUniqueID()) || child(owner) != child
            || owner.posX != child.posX || owner.posY != child.posY || owner.posZ != child.posZ
            || owner.rotationYaw != child.rotationYaw || owner.rotationPitch != child.rotationPitch
            || !Float.isFinite(owner.rotationYaw) || !Float.isFinite(child.rotationYaw)
            || owner.rotationPitch % 360 != 0 || child.rotationPitch % 360 != 0
            || child.width != 0 || child.height != 0 || !child.noClip || !child.isInvisible()) return false;
        try {
            Api host = api(); Object name = host.name.get(owner);
            return host.getBoat.invoke(child) == owner && owner.getUniqueID().equals(host.boatUUID.get(child))
                && "oak".equals(host.getType.invoke(owner)) && "minecraft".equals(host.domain.get(owner))
                && (name == null || "".equals(name));
        } catch (ReflectiveOperationException failure) { throw new IOException("检查双座船归属失败", failure); }
    }

    public static boolean configuration(Entity owner) throws IOException {
        return boat(owner) && owner.worldObj instanceof WorldServer && derivedSeat(child(owner), (WorldServer) owner.worldObj);
    }

    public static boolean derivedSeat(Entity entity, WorldServer world) throws IOException {
        if (!seat(entity)) return false;
        try {
            Entity owner = (Entity) api().getBoat.invoke(entity);
            return pair(owner, entity) && owner.addedToChunk && entity.addedToChunk
                && owner.chunkCoordX == entity.chunkCoordX && owner.chunkCoordY == entity.chunkCoordY && owner.chunkCoordZ == entity.chunkCoordZ
                && world.getEntityByID(owner.getEntityId()) == owner && world.getEntityByID(entity.getEntityId()) == entity;
        } catch (ReflectiveOperationException failure) { throw new IOException("检查现场派生座位失败", failure); }
    }

    private static boolean inside(Entity entity, CaptureRequest request) {
        return entity.posX >= request.minX && entity.posX < request.maxX + 1D && entity.posY >= request.minY && entity.posY < request.maxY + 1D
            && entity.posZ >= request.minZ && entity.posZ < request.maxZ + 1D;
    }

    /** 遇到seat时同一步保存owner，沿现有来源UUID持久去重；从不依赖未来tick才补出owner。 */
    public static Entity captureOwner(Entity entity, WorldServer world, Chunk chunk, CaptureRequest request) throws IOException {
        if (!boat(entity) && !seat(entity) || !installationProblem().isEmpty()) return null;
        Entity owner;
        try { owner = boat(entity) ? entity : (Entity) api().getBoat.invoke(entity); }
        catch (ReflectiveOperationException failure) { throw new IOException("读取来源双座船归属失败", failure); }
        if (!boat(owner)) return null;
        Entity child = child(owner);
        if (!pair(owner, child) || !derivedSeat(child, world) || !inside(owner, request) || !inside(child, request)
            || owner.chunkCoordX != chunk.xPosition || owner.chunkCoordZ != chunk.zPosition) return null;
        int visits = 0, seats = 0;
        for (java.util.List section : chunk.entityLists) for (Object value : section) {
            if (++visits > 1024) return null;
            Entity found = (Entity) value;
            if (!seat(found) || found.isDead) continue;
            try { if (api().getBoat.invoke(found) == owner || owner.getUniqueID().equals(api().boatUUID.get(found))) seats++; }
            catch (ReflectiveOperationException failure) { throw new IOException("检查来源座位唯一性失败", failure); }
        }
        if (seats != 1) return null;
        NBTTagCompound raw = new NBTTagCompound(); owner.writeToNBT(raw);
        if (!ForgeEtFuturumBoatInput.pair(raw)) return null;
        NBTTagCompound seat = raw.getCompoundTag("Seat");
        return seat.getLong("UUIDMost") == child.getUniqueID().getMostSignificantBits()
            && seat.getLong("UUIDLeast") == child.getUniqueID().getLeastSignificantBits() ? owner : null;
    }

    private static Outcome unknown(String problem) { return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), problem); }
    private static boolean live(Entity owner, Entity seat, ForgeConstructionChunks chunks, BooleanSupplier live) throws IOException {
        // 每次副作用前后的准入包含当前物品/双座配置；受理回调改配置后立即停止并保留一次预扣。
        return live.getAsBoolean() && installationProblem().isEmpty() && !owner.isDead && ForgeEntityConstruction.usable(owner, chunks, live)
            && (seat == null || !seat.isDead && ForgeEntityConstruction.usable(seat, chunks, live));
    }

    static Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks, BooleanSupplier live) throws IOException {
        if (!live.getAsBoolean()) return unknown("双座船执行用途已失效");
        Entity owner = create(world, action.target), seat;
        if (!live(owner, null, chunks, live)) return unknown("双座船构造后用途或区块占用已失效");
        try {
            Api host = api(); seat = (Entity) host.seat.getConstructor(World.class).newInstance(world);
            if (!live(owner, null, chunks, live)) return unknown("座位构造后用途已失效");
            seat.copyLocationAndAnglesFrom(owner);
            if (!live(owner, seat, chunks, live)) return unknown("座位定位后用途或区块占用已失效");
            host.setBoat.invoke(seat, owner);
            if (!live(owner, seat, chunks, live)) return unknown("座位关联后用途或区块占用已失效");
            host.setSeat.invoke(owner, seat);
            if (!live(owner, seat, chunks, live) || !pair(owner, seat)) return unknown("船体关联后派生归属已变化");
        } catch (ReflectiveOperationException failure) { throw new IOException("建立双座船派生归属失败", failure); }
        // 两对象在入世界前已互认，原模组下一tick不会再创建第二seat。部分受理不删除回滚，也不猜退款。
        boolean ownerAccepted = world.spawnEntityInWorld(owner);
        if (!live(owner, seat, chunks, live) || !ownerAccepted || world.getEntityByID(owner.getEntityId()) != owner
            || !pair(owner, seat)) return unknown("双座船本体受理未完整确认，保留一次预扣");
        boolean seatAccepted = world.spawnEntityInWorld(seat);
        if (!live(owner, seat, chunks, live) || !seatAccepted || world.getEntityByID(owner.getEntityId()) != owner
            || world.getEntityByID(seat.getEntityId()) != seat || !pair(owner, seat)) return unknown("双座船部分受理，保留一次预扣待核对");
        Actual after = ForgeVehicleConstruction.observe(world, action.target, chunks, false);
        if (!live(owner, seat, chunks, live) || !pair(owner, seat)
            || !action.target.interpretation.comparisonState().equals(SemanticFields.get(after.state, "entity")))
            return unknown("双座船受理后现场未完整匹配");
        return new Outcome(Disposition.APPLIED, true, action.materials, Collections.emptyList(), "");
    }
}
