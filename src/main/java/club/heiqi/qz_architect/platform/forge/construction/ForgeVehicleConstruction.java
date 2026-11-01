package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.block.BlockRailBase;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityBoat;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.item.EntityMinecartChest;
import net.minecraft.entity.item.EntityMinecartEmpty;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.entity.item.EntityMinecartHopper;
import net.minecraft.entity.item.EntityMinecartTNT;
import net.minecraft.inventory.IInventory;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import club.heiqi.qz_architect.content.vanilla.InventoryConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeVehicleInput;

/** 六种生存车辆复用ENTITY安装与IInventory内容动作；只在目标局部窗口匹配，不追踪移动后的全世界UUID。 */
final class ForgeVehicleConstruction {
    private ForgeVehicleConstruction() {}

    static boolean accepts(Target target) { return target.interpretation != null
        && (VanillaVehicles.IDENTITIES.contains(target.interpretation.identity) || ForgeEtFuturumBoatHost.accepts(target)); }

    private static Class<?> implementation(String identity) {
        if (VanillaVehicles.BOAT.equals(identity)) return EntityBoat.class;
        if (VanillaVehicles.RIDEABLE.equals(identity)) return EntityMinecartEmpty.class;
        if (VanillaVehicles.CHEST.equals(identity)) return EntityMinecartChest.class;
        if (VanillaVehicles.FURNACE.equals(identity)) return EntityMinecartFurnace.class;
        if (VanillaVehicles.TNT.equals(identity)) return EntityMinecartTNT.class;
        if (VanillaVehicles.HOPPER.equals(identity)) return EntityMinecartHopper.class;
        return null;
    }

    static Entity create(WorldServer world, Target target) throws IOException {
        if (ForgeEtFuturumBoatHost.accepts(target)) return ForgeEtFuturumBoatHost.create(world, target);
        Interpretation value = target.interpretation;
        if (value == null || !value.semanticComplete) throw new ForgeBlockContent.HostEncodingGap(value == null ? "车辆缺少正式解释" : value.problem);
        ForgeVehicleInput.materials(value);
        float yaw;
        try { yaw = VanillaVehicles.heading(SemanticFields.get(value.state, "pose")); }
        catch (IOException unsupported) { throw new ForgeBlockContent.HostEncodingGap(unsupported.getMessage()); }
        double[] point = EntityPose.position(SemanticFields.get(value.state, "pose"));
        if (point[0] < -30000000 || point[0] >= 30000000 || point[2] < -30000000 || point[2] >= 30000000
            || point[1] < 0 || point[1] >= world.getHeight()) throw new ForgeBlockContent.HostEncodingGap("车辆目标超出宿主坐标范围");
        Entity entity;
        switch (value.identity) {
            case VanillaVehicles.BOAT: entity = new EntityBoat(world); break;
            case VanillaVehicles.RIDEABLE: entity = new EntityMinecartEmpty(world); break;
            case VanillaVehicles.CHEST: entity = new EntityMinecartChest(world); break;
            case VanillaVehicles.FURNACE: entity = new EntityMinecartFurnace(world); break;
            case VanillaVehicles.TNT: entity = new EntityMinecartTNT(world); break;
            case VanillaVehicles.HOPPER: entity = new EntityMinecartHopper(world); break;
            default: throw new ForgeBlockContent.HostEncodingGap("当前宿主未声明该车辆");
        }
        // 带位置构造器会给Boat额外增加yOffset；正式pose已经是实际位置，不能重复平移。
        entity.setPosition(point[0], point[1], point[2]);
        entity.rotationYaw = entity.prevRotationYaw = yaw; entity.rotationPitch = entity.prevRotationPitch = 0;
        String name = SemanticFields.text(value.state, "name");
        if (entity instanceof EntityMinecart && name != null && !name.isEmpty()) ((EntityMinecart) entity).setMinecartName(name);
        if (!ForgeEntityConstruction.normalBehavior(entity)) throw new ForgeBlockContent.HostEncodingGap("新车辆含当前未解释的持久或扩展行为");
        return entity;
    }

    private static int[] region(Entity entity) throws IOException {
        AxisAlignedBB box = entity.boundingBox;
        double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS) + 1;
        int[] area = { MathHelper.floor_double((box.minX - radius) / 16), MathHelper.floor_double((box.minZ - radius) / 16),
            MathHelper.floor_double((box.maxX + radius) / 16), MathHelper.floor_double((box.maxZ + radius) / 16) };
        long width = (long) area[2] - area[0] + 1, depth = (long) area[3] - area[1] + 1;
        if (width <= 0 || depth <= 0 || width > 64 || depth > 64 || width * depth > 64)
            throw new ForgeBlockContent.HostEncodingGap("车辆局部观察的区块工作集超过内部额度");
        return area;
    }

    static boolean prepare(WorldServer world, Target target, ForgeConstructionChunks chunks, long deadline) throws IOException {
        return chunks.retainRegions(Collections.singletonList(region(create(world, target))), deadline);
    }

    private static boolean configuration(Entity actual, Interpretation wanted) throws IOException {
        if (club.heiqi.qz_architect.content.etfuturum.EtFuturumBoats.BOAT.equals(wanted.identity))
            return ForgeEtFuturumBoatHost.configuration(actual);
        if (actual.getClass() != implementation(wanted.identity) || actual.isDead || !ForgeEntityConstruction.normalBehavior(actual)
            || !Float.isFinite(actual.rotationYaw) || actual.rotationPitch % 360 != 0) return false;
        if (actual instanceof EntityMinecart) {
            EntityMinecart cart = (EntityMinecart) actual;
            String name = SemanticFields.text(wanted.state, "name");
            if (cart.hasDisplayTile() || !Objects.equals(name == null || name.isEmpty() ? null : name, cart.func_95999_t())) return false;
            if (cart instanceof EntityMinecartTNT && ((EntityMinecartTNT) cart).isIgnited()) return false;
        }
        return true;
    }

    private static boolean matches(Entity actual, Interpretation wanted) throws IOException {
        if (!configuration(actual, wanted)) return false;
        double[] point = EntityPose.position(SemanticFields.get(wanted.state, "pose"));
        if (actual.posX != point[0] || actual.posY != point[1] || actual.posZ != point[2]) return false;
        float yaw = actual.rotationYaw % 360;
        if (yaw > 180) yaw -= 360;
        if (yaw < -180) yaw += 360;
        return club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.sameOrientation(
            EntityPose.from(0, 0, 0, yaw, 0), SemanticFields.get(wanted.state, "pose"));
    }

    private static int[] track(WorldServer world, Entity entity) {
        int x = MathHelper.floor_double(entity.posX), y = MathHelper.floor_double(entity.posY), z = MathHelper.floor_double(entity.posZ);
        if (y > 0 && BlockRailBase.func_150049_b_(world, x, y - 1, z)) y--;
        return BlockRailBase.func_150051_a(world.getBlock(x, y, z)) ? new int[] { x, y, z } : null;
    }

    /** 归所属Source的一个配对执行槽，只记录本Source明确APPLIED的箱/漏斗载体；切record或close即释放。 */
    static final class Binding {
        private club.heiqi.qz_architect.core.content.RecordRef ref;
        private SemanticValue installation;
        private Entity entity;
        private int[] anchor;
        private Block rail;
        private int metadata, shape;

        void retain(Target target) { if (!Objects.equals(ref, target.ref)) clear(); }
        void clear() { ref = null; installation = null; entity = null; anchor = null; rail = null; }
        private boolean owns(Target target) { return entity != null && Objects.equals(ref, target.ref) && target.interpretation != null
            && Objects.equals(installation, target.interpretation.comparisonState()); }
        private void accepted(WorldServer world, Target target, Entity candidate) {
            clear();
            if (!(candidate instanceof EntityMinecartChest) && !(candidate instanceof EntityMinecartHopper)) return;
            int[] track = track(world, candidate);
            if (track == null) return;
            Block block = world.getBlock(track[0], track[1], track[2]);
            int data = world.getBlockMetadata(track[0], track[1], track[2]);
            int geometry = ((BlockRailBase) block).getBasicRailMetadata(world, (EntityMinecart) candidate, track[0], track[1], track[2]);
            ref = target.ref; installation = target.interpretation.comparisonState(); entity = candidate; anchor = track;
            rail = block; metadata = data; shape = geometry;
        }
        private Entity docked(WorldServer world, Target target, ForgeConstructionChunks chunks) throws IOException {
            if (!owns(target) || !ForgeEntityConstruction.usable(entity, chunks, () -> true)
                || world.getEntityByID(entity.getEntityId()) != entity || !configuration(entity, target.interpretation)) return null;
            int[] current = track(world, entity);
            if (!java.util.Arrays.equals(anchor, current) || world.getBlock(anchor[0], anchor[1], anchor[2]) != rail
                || world.getBlockMetadata(anchor[0], anchor[1], anchor[2]) != metadata
                || ((BlockRailBase) rail).getBasicRailMetadata(world, (EntityMinecart) entity, anchor[0], anchor[1], anchor[2]) != shape) return null;
            // 公开几何函数只读取当前轨道；不推进tick、不恢复速度，精确核对运行后的合法轨道落位。
            net.minecraft.util.Vec3 point = ((EntityMinecart) entity).func_70489_a(entity.posX, entity.posY, entity.posZ);
            if (point == null || point.xCoord != entity.posX || point.yCoord != entity.posY || point.zCoord != entity.posZ) return null;
            return entity;
        }
    }

    private static final class Observation {
        final Actual actual;
        final Entity entity;
        Observation(Actual actual, Entity entity) { this.actual = actual; this.entity = entity; }
    }

    private static Actual problem(Target target, String problem) {
        return new Actual(target, "qz:unknown_vehicle", SemanticValue.properties(), 0, false, false, Collections.emptyList(), false, problem);
    }

    private static Observation find(WorldServer world, Target target, ForgeConstructionChunks chunks, boolean loadedOnly) throws IOException {
        if (target.interpretation == null || !target.interpretation.semanticComplete)
            return new Observation(problem(target, target.interpretation == null ? "车辆缺少正式解释" : target.interpretation.problem), null);
        Entity wanted = create(world, target);
        int[] area = region(wanted);
        for (int x = area[0]; x <= area[2]; x++) for (int z = area[1]; z <= area[3]; z++) {
            if (loadedOnly) { if (!world.getChunkProvider().chunkExists(x, z)) return null; }
            else if (!chunks.holds(x << 4, z << 4)) throw new IOException("车辆现场必需区块尚未持有");
        }
        AxisAlignedBB box = wanted.boundingBox;
        int visited = 0, occupants = 0;
        Entity matching = null;
        List<SemanticValue> observed = new ArrayList<>(), supports = new ArrayList<>();
        double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS);
        int low = Math.max(0, MathHelper.floor_double((box.minY - radius) / 16)), high = Math.min(15, MathHelper.floor_double((box.maxY + radius) / 16));
        for (int x = area[0]; x <= area[2]; x++) for (int z = area[1]; z <= area[3]; z++) {
            Chunk chunk = world.getChunkFromChunkCoords(x, z);
            for (int section = low; section <= high; section++) for (Object value : chunk.entityLists[section]) {
                if (++visited > 1024) return new Observation(problem(target, "车辆现场局部实体访问超过内部额度"), null);
                Entity entity = (Entity) value;
                if (entity.isDead || !entity.boundingBox.intersectsWith(box)) continue;
                if (ForgeEtFuturumBoatHost.accepts(target) && ForgeEtFuturumBoatHost.derivedSeat(entity, world)) continue;
                if (++occupants > 1) return new Observation(new Actual(target, "qz:vehicle_conflict", SemanticValue.properties(),
                    0, false, true, Collections.emptyList(), false), null);
                boolean match = matches(entity, target.interpretation);
                if (match) matching = entity;
                observed.add(SemanticValue.properties(SemanticValue.property("uuid", SemanticValue.text(entity.getUniqueID().toString())),
                    SemanticValue.property("match", SemanticValue.bool(match))));
            }
        }
        // 与原版物品放置一致保留Boat的收缩碰撞空间；水方块无碰撞盒，地表同样允许放置。
        AxisAlignedBB collisionBox = (wanted instanceof EntityBoat || ForgeEtFuturumBoatHost.boat(wanted)) ? box.contract(.1, .1, .1) : box;
        List<AxisAlignedBB> collisions = new ArrayList<>();
        boolean collision = false, supported = false;
        for (int x = MathHelper.floor_double(box.minX); x <= MathHelper.floor_double(box.maxX); x++)
            for (int y = MathHelper.floor_double(box.minY) - 1; y <= MathHelper.floor_double(box.maxY); y++)
                for (int z = MathHelper.floor_double(box.minZ); z <= MathHelper.floor_double(box.maxZ); z++) {
                    if (y < 0 || y >= world.getHeight()) { collision = true; continue; }
                    Block block = world.getBlock(x, y, z);
                    block.addCollisionBoxesToList(world, x, y, z, collisionBox, collisions, wanted);
                    if (!collisions.isEmpty()) collision = true;
                    collisions.clear();
                    if ((wanted instanceof EntityBoat || ForgeEtFuturumBoatHost.boat(wanted)) && y <= MathHelper.floor_double(box.minY))
                        supported |= block.getMaterial() == Material.water || block.getMaterial().isSolid();
                    supports.add(SemanticValue.text(x + "," + y + "," + z + ":" + Block.blockRegistry.getNameForObject(block) + ":" + world.getBlockMetadata(x, y, z)));
                }
        if (wanted instanceof EntityMinecart) {
            int x = MathHelper.floor_double(wanted.posX), y = MathHelper.floor_double(wanted.posY), z = MathHelper.floor_double(wanted.posZ);
            if (y > 0 && BlockRailBase.func_150049_b_(world, x, y - 1, z)) y--;
            supported = BlockRailBase.func_150051_a(world.getBlock(x, y, z));
            if (supported) {
                int rail = ((BlockRailBase) world.getBlock(x, y, z)).getBasicRailMetadata(world, (EntityMinecart) wanted, x, y, z);
                supports.add(SemanticValue.text("rail:" + x + "," + y + "," + z + ":" + rail));
            }
        }
        SemanticValue state = SemanticValue.properties(SemanticValue.property("occupants", SemanticValue.list(observed)),
            SemanticValue.property("supports", SemanticValue.list(supports)), SemanticValue.property("collision", SemanticValue.bool(collision)));
        if (matching != null) state = SemanticFields.with(state, "entity", target.interpretation.comparisonState());
        return new Observation(new Actual(target, matching == null ? "minecraft:air" : target.interpretation.identity, state,
            matching == null ? 0 : matching.getEntityId(), false, supported, Collections.emptyList(), occupants == 0 && !collision), matching);
    }

    static Actual observe(WorldServer world, Target target, ForgeConstructionChunks chunks, boolean loadedOnly) throws IOException {
        return observe(world, target, chunks, loadedOnly, null);
    }

    static Actual observe(WorldServer world, Target target, ForgeConstructionChunks chunks, boolean loadedOnly, Binding binding) throws IOException {
        Observation found;
        if (binding != null && binding.owns(target) && InventoryConstruction.CONTRACT.equals(target.content.contract)) {
            Entity candidate = binding.docked(world, target, chunks);
            found = new Observation(new Actual(target, candidate == null ? "minecraft:air" : target.interpretation.identity,
                SemanticValue.properties(), 0, false, true, Collections.emptyList(), false), candidate);
        } else found = find(world, target, chunks, loadedOnly);
        if (found == null) return null;
        if (!InventoryConstruction.CONTRACT.equals(target.content.contract)) return found.actual;
        if (!(found.entity instanceof IInventory)) return found.actual.problem.isEmpty()
            ? new Actual(target, "minecraft:air", SemanticValue.properties(), 0, false, false, Collections.emptyList(), false)
            : problem(target, found.actual.problem);
        Actual inventory = ForgeInventoryConstruction.readInventory(target, target.interpretation.identity, found.entity.getEntityId(), (IInventory) found.entity, "");
        return new Actual(target, inventory.identity, SemanticFields.with(inventory.state, "entity_uuid", SemanticValue.text(found.entity.getUniqueID().toString())),
            inventory.sourceToken, false, inventory.solidSupport, inventory.members, inventory.replaceable, inventory.problem);
    }

    private static Outcome unknown(String problem) { return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), problem); }

    static Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks, BooleanSupplier live) throws IOException {
        return execute(world, action, chunks, live, null);
    }

    static Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks, BooleanSupplier live, Binding binding) throws IOException {
        if (InventoryConstruction.CONTRACT.equals(action.target.content.contract)) {
            Observation found;
            if (binding != null && binding.owns(action.target)) {
                Entity candidate = binding.docked(world, action.target, chunks);
                found = new Observation(problem(action.target, "载体受理归属已变化"), candidate);
            } else found = find(world, action.target, chunks, false);
            if (found == null || !(found.entity instanceof IInventory))
                return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), "车辆库存载体已变化，保留内容");
            Entity entity = found.entity;
            return ForgeInventoryConstruction.executeInventory(action, (IInventory) entity,
                () -> observe(world, action.target, chunks, false, binding),
                () -> ForgeEntityConstruction.usable(entity, chunks, live) && !entity.isDead && world.getEntityByID(entity.getEntityId()) == entity);
        }
        Actual before = observe(world, action.target, chunks, false);
        if (!before.problem.isEmpty() || !before.replaceable || !before.solidSupport || !Objects.equals(before.state, action.expected.state))
            return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), "车辆现场已变化，保留现场");
        if (ForgeEtFuturumBoatHost.accepts(action.target)) return ForgeEtFuturumBoatHost.execute(world, action, chunks, live);
        Entity entity = create(world, action.target);
        if (!ForgeEntityConstruction.usable(entity, chunks, live)) return unknown("车辆受理前宿主用途或区块占用已释放，保留预扣待核对");
        boolean accepted = world.spawnEntityInWorld(entity);
        if (!ForgeEntityConstruction.usable(entity, chunks, live) || !accepted || entity.isDead || world.getEntityByID(entity.getEntityId()) != entity
            || !matches(entity, action.target.interpretation)) return unknown("车辆受理后的身份、完整状态或宿主归属未确认，保留预扣待核对");
        if (binding != null) binding.accepted(world, action.target, entity);
        if (!ForgeEntityConstruction.usable(entity, chunks, live)) {
            if (binding != null) binding.clear();
            return unknown("车辆受理期间宿主归属已释放，保留预扣待核对");
        }
        return new Outcome(Disposition.APPLIED, true, action.materials, Collections.emptyList(), "");
    }
}
