package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityHanging;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityPainting;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;
import club.heiqi.qz_architect.platform.forge.content.ForgePlaceableEntityInput;

/** 实体只在现有Source执行边界提交；不拆除冲突，不把现场满足记作自身执行。 */
public final class ForgeEntityConstruction implements ConstructionCapability {
    /** 宿主单项观察的明确访问额度；超过后反馈UNKNOWN，防密集实体区阻塞tick，不裁剪成空现场。 */
    private static final int MAX_ENTITY_VISITS = 1024;
    @Override public Result compare(ContentRecord target, Actual actual, Mode mode) { return plan(target, actual, mode, false).result; }
    @Override public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) { return plan(target, actual, mode, force); }
    @Override public Plan plan(ContentRecord record, Actual actual, Mode mode, boolean force) {
        Interpretation value = actual.target.interpretation;
        if (value == null || !value.semanticComplete || value.problem != null && !value.problem.isEmpty())
            return new Plan(Result.of(Status.UNSUPPORTED, value == null ? "实体缺少正式解释" : value.problem), null);
        if (!actual.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, actual.problem), null);
        if (value.comparisonState().equals(SemanticFields.get(actual.state, "entity")))
            return new Plan(Result.of(Status.SATISFIED, "现场实体完整匹配"), null);
        if (!actual.replaceable || !actual.solidSupport)
            return new Plan(Result.of(Status.CONFLICT, "实体目标占用、支撑或已有内容冲突，保留现场"), null);
        try {
            String hostProblem = ForgeEtFuturumBoatHost.accepts(actual.target) ? ForgeEtFuturumBoatHost.installationProblem()
                : club.heiqi.qz_architect.content.vanilla.VanillaVehicles.BOAT.equals(value.identity) ? ForgeEtFuturumBoatHost.nativeProblem() : "";
            if (!hostProblem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, hostProblem), null);
            Action action = new Action(Operation.ENTITY, Collections.singletonList(new Placement(actual.target,
                value.identity, value.state, false, actual)), false, ForgeVehicleConstruction.accepts(actual.target)
                    ? ForgeEtFuturumBoatHost.accepts(actual.target) ? ForgeEtFuturumBoatHost.materials()
                        : club.heiqi.qz_architect.platform.forge.content.ForgeVehicleInput.materials(value) : ForgePlaceableEntityInput.materials(value), Collections.emptyList());
            return new Plan(Result.of(Status.NEEDED, "安装可生存实体"), action);
        } catch (IOException gap) {
            return new Plan(Result.of(Status.UNSUPPORTED, gap.getMessage()), null);
        }
    }

    /** 默认构造没有试画读世界；选定motive后才计算一次精确目标几何。 */
    static EntityHanging create(WorldServer world, Target target) throws IOException {
        Interpretation content = target.interpretation;
        if (content == null || !VanillaPlaceableEntities.IDENTITIES.contains(content.identity))
            throw new ForgeBlockContent.HostEncodingGap("宿主未声明该可摆放实体");
        SemanticValue state = content.state;
        EntityHanging entity;
        if (VanillaPlaceableEntities.PAINTING.equals(content.identity)) {
            EntityPainting painting = new EntityPainting(world);
            EntityPainting.EnumArt found = null;
            for (EntityPainting.EnumArt art : EntityPainting.EnumArt.values())
                if (art.title.equals(SemanticFields.text(state, "motive"))) found = art;
            if (found == null || found.sizeX != SemanticFields.integer(state, "width", 0)
                || found.sizeY != SemanticFields.integer(state, "height", 0))
                throw new ForgeBlockContent.HostEncodingGap("当前宿主无法表达目标画幅");
            painting.art = found;
            entity = painting;
        } else {
            EntityItemFrame frame = new EntityItemFrame(world);
            SemanticValue item = SemanticFields.get(state, "item");
            if (item != null) {
                ItemStack stack = ForgePlaceableEntityInput.displayedItem(item);
                if (stack == null || stack.stackSize != 1) throw new ForgeBlockContent.HostEncodingGap("展示物不可重建为精确一件物品");
                // 候选仅验证物品可重建；DataWatcher设置会通知世界，实际赋值必须留在execute边界。
            }
            int rotation = SemanticFields.integer(state, "rotation", -1);
            if (rotation < 0 || rotation > 3) throw new ForgeBlockContent.HostEncodingGap("展示框旋转超出宿主范围");
            entity = frame;
        }
        long[] anchor = VanillaPlaceableEntities.anchor(state);
        if (anchor[0] < -30000000 || anchor[0] >= 30000000 || anchor[2] < -30000000 || anchor[2] >= 30000000
            || anchor[1] < 0 || anchor[1] >= world.getHeight()) throw new ForgeBlockContent.HostEncodingGap("实体锚点超出宿主坐标范围");
        entity.field_146063_b = Math.toIntExact(anchor[0]); entity.field_146064_c = Math.toIntExact(anchor[1]);
        entity.field_146062_d = Math.toIntExact(anchor[2]);
        int direction = SemanticFields.integer(state, "direction", -1);
        if (direction < 0 || direction > 3) throw new ForgeBlockContent.HostEncodingGap("实体挂载方向不可表达");
        entity.setDirection(direction);
        if (!normalBehavior(entity)) throw new ForgeBlockContent.HostEncodingGap("新实体包含当前未支持的持久或扩展行为");
        double[] position = EntityPose.position(SemanticFields.get(state, "pose"));
        if (entity.posX != position[0] || entity.posY != position[1] || entity.posZ != position[2])
            throw new ForgeBlockContent.HostEncodingGap("宿主挂载几何与目标连续位置不符");
        return entity;
    }

    static int[] region(Entity entity) {
        AxisAlignedBB box = entity.boundingBox;
        // 查询直接遍历已持有Chunk中的分段列表；覆盖MAX_ENTITY_RADIUS，避免漏掉跨chunk大实体。
        double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS);
        return new int[] { MathHelper.floor_double(Math.min(box.minX, box.maxX) - radius) >> 4,
            MathHelper.floor_double(Math.min(box.minZ, box.maxZ) - radius) >> 4,
            MathHelper.floor_double(Math.max(box.minX, box.maxX) + radius) >> 4,
            MathHelper.floor_double(Math.max(box.minZ, box.maxZ) + radius) >> 4 };
    }

    static boolean prepare(WorldServer world, Target target, ForgeConstructionChunks chunks, long deadline) throws IOException {
        if (ForgeVehicleConstruction.accepts(target)) return ForgeVehicleConstruction.prepare(world, target, chunks, deadline);
        if (target.interpretation == null || !target.interpretation.semanticComplete) return true;
        return chunks.retainRegions(Collections.singletonList(region(create(world, target))), deadline);
    }

    private static final java.lang.reflect.Field DROP_CHANCE = field(EntityItemFrame.class, "itemDropChance", "field_82337_e"),
        CUSTOM_DATA = field(Entity.class, "customEntityData"), EXTENSIONS = field(Entity.class, "extendedProperties"),
        INVULNERABLE = field(Entity.class, "invulnerable", "field_83001_bt");

    private static java.lang.reflect.Field field(Class<?> type, String... names) {
        for (String name : names) try {
            java.lang.reflect.Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException missing) { /* 在开发名和运行时SRG名之间选择。 */ }
        return null;
    }

    private static Object read(java.lang.reflect.Field field, Object value) throws IOException {
        if (field == null) throw new ForgeBlockContent.HostEncodingGap("实体只读行为字段当前不可访问");
        try { return field.get(value); }
        catch (IllegalAccessException failure) { throw new IOException("实体只读行为字段访问失败", failure); }
    }

    static NBTTagCompound entityData(Entity entity) throws IOException { return (NBTTagCompound) read(CUSTOM_DATA, entity); }

    static boolean normalBehavior(Entity entity) throws IOException { return normalBehavior(entity, false); }

    static boolean normalBehavior(Entity entity, boolean intrinsicInvulnerable) throws IOException {
        // 原模组内生seat固定覆写为无敌，来源持久Invulnerable仍须为false；其它扩展行为逐项保留门槛。
        if (entity.isEntityInvulnerable() && !intrinsicInvulnerable || (Boolean) read(INVULNERABLE, entity)) return false;
        Object data = read(CUSTOM_DATA, entity), extensions = read(EXTENSIONS, entity);
        if (!ForgeRailcraftTntPersistence.extensions(entity, (java.util.Map<?, ?>) extensions) || data != null && !((NBTTagCompound) data).hasNoTags()
            && !ForgeRailcraftCarts.derivedData(entity, (NBTTagCompound) data)) return false;
        return !(entity instanceof EntityItemFrame) || Float.floatToRawIntBits((Float) read(DROP_CHANCE, entity)) == Float.floatToRawIntBits(1F);
    }

    /** 只比较目标已计费的字段；不序列化现场Entity，不触发扩展saveNBTData，也不复制任意大现场Item tag。 */
    private static SemanticValue observeEntity(EntityHanging entity, Interpretation wanted) throws IOException {
        SemanticValue state = wanted.state;
        Class<?> implementation = VanillaPlaceableEntities.PAINTING.equals(wanted.identity) ? EntityPainting.class : EntityItemFrame.class;
        if (entity.getClass() != implementation || !normalBehavior(entity)
            || entity.hangingDirection != SemanticFields.integer(state, "direction", -1)
            || !VanillaPlaceableEntities.matchesRotation(entity.hangingDirection, entity.rotationYaw, entity.rotationPitch)) return null;
        long[] anchor = VanillaPlaceableEntities.anchor(state);
        double[] point = EntityPose.position(SemanticFields.get(state, "pose"));
        if (entity.field_146063_b != anchor[0] || entity.field_146064_c != anchor[1] || entity.field_146062_d != anchor[2]
            || entity.posX != point[0] || entity.posY != point[1] || entity.posZ != point[2]
            || entity.getWidthPixels() != SemanticFields.integer(state, "width", 0)
            || entity.getHeightPixels() != SemanticFields.integer(state, "height", 0)) return null;
        if (entity instanceof EntityPainting) {
            if (!((EntityPainting) entity).art.title.equals(SemanticFields.text(state, "motive"))) return null;
        } else {
            EntityItemFrame frame = (EntityItemFrame) entity;
            if (frame.getRotation() != SemanticFields.integer(state, "rotation", -1)) return null;
            SemanticValue item = SemanticFields.get(state, "item");
            ItemStack actual = frame.getDisplayedItem();
            if (item == null) { if (actual != null) return null; }
            else {
                ItemStack desired = ForgePlaceableEntityInput.displayedItem(item);
                if (actual == null || actual.stackSize != 1 || actual.getItem() != desired.getItem()
                    || actual.getItemDamage() != desired.getItemDamage() || !ItemStack.areItemStackTagsEqual(desired, actual)) return null;
            }
        }
        return wanted.comparisonState();
    }

    // 1.7.10的setDirection在薄法向生成min>max；查询须有序，两份相同反向盒直接intersectsWith会漏掉自身。
    // 原版实体的boundingBox保持原样，候选相交按标量比较，避免为每个现场实体分配查询盒。
    private static boolean intersects(AxisAlignedBB first, AxisAlignedBB second) {
        return first != null && second != null
            && Math.max(first.minX, first.maxX) > Math.min(second.minX, second.maxX)
            && Math.min(first.minX, first.maxX) < Math.max(second.minX, second.maxX)
            && Math.max(first.minY, first.maxY) > Math.min(second.minY, second.maxY)
            && Math.min(first.minY, first.maxY) < Math.max(second.minY, second.maxY)
            && Math.max(first.minZ, first.maxZ) > Math.min(second.minZ, second.maxZ)
            && Math.min(first.minZ, first.maxZ) < Math.max(second.minZ, second.maxZ);
    }

    /** 观察只消费已存在区块；数量超过限额保持未知，不创建整世界实体列表。 */
    static Actual observe(WorldServer world, Target target, ForgeConstructionChunks chunks, boolean loadedOnly) throws IOException {
        if (ForgeVehicleConstruction.accepts(target)) return ForgeVehicleConstruction.observe(world, target, chunks, loadedOnly);
        if (target.interpretation == null || !target.interpretation.semanticComplete) return new Actual(target, "qz:unknown_entity",
            SemanticValue.properties(), 0, false, false, Collections.emptyList(), false,
            target.interpretation == null ? "实体缺少正式解释" : target.interpretation.problem);
        EntityHanging wanted = create(world, target);
        int[] region = region(wanted);
        for (int x = region[0]; x <= region[2]; x++) for (int z = region[1]; z <= region[3]; z++) {
            if (loadedOnly && !world.getChunkProvider().chunkExists(x, z)) return null;
            if (!loadedOnly && !chunks.holds(x << 4, z << 4)) throw new IOException("实体占用查询区域未完整持有");
        }
        AxisAlignedBB raw = wanted.boundingBox;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(Math.min(raw.minX, raw.maxX), Math.min(raw.minY, raw.maxY),
            Math.min(raw.minZ, raw.maxZ), Math.max(raw.minX, raw.maxX), Math.max(raw.minY, raw.maxY), Math.max(raw.minZ, raw.maxZ)),
            nearby = box.expand(.25, .25, .25);
        List<SemanticValue> observed = new ArrayList<>(), support = new ArrayList<>();
        SemanticValue matched = null;
        int intersecting = 0, visited = 0;
        boolean collision = false;
        double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS);
        int low = Math.max(0, MathHelper.floor_double((box.minY - radius) / 16)), high = Math.min(15, MathHelper.floor_double((box.maxY + radius) / 16));
        for (int x = region[0]; x <= region[2]; x++) for (int z = region[1]; z <= region[3]; z++) {
            Chunk chunk = world.getChunkFromChunkCoords(x, z);
            for (int section = low; section <= high; section++) for (Object object : chunk.entityLists[section]) {
                if (++visited > MAX_ENTITY_VISITS) return new Actual(target, "qz:unknown_entity", SemanticValue.properties(), 0, false,
                    false, Collections.emptyList(), false, "实体现场局部查询超过有界额度");
                Entity entity = (Entity) object;
                if (entity.isDead || !intersects(entity.boundingBox, nearby)) continue;
                AxisAlignedBB otherBox = entity.getBoundingBox(), collisionBox = wanted.getCollisionBox(entity);
                if (intersects(otherBox, box) || intersects(collisionBox, box)) collision = true;
                if (!(entity instanceof EntityHanging) || !intersects(entity.boundingBox, box)) continue;
                intersecting++;
                if (intersecting > 1) return new Actual(target, "qz:entity_conflict",
                    SemanticValue.properties(SemanticValue.property("overlap", SemanticValue.bool(true))), 0, false,
                    true, Collections.emptyList(), false);
                SemanticValue state = observeEntity((EntityHanging) entity, target.interpretation);
                observed.add(SemanticValue.properties(SemanticValue.property("uuid", SemanticValue.text(entity.getUniqueID().toString())),
                    SemanticValue.property("state", state == null ? SemanticValue.text(entity.getClass().getName()) : state)));
                if (state != null && state.equals(target.interpretation.comparisonState())) matched = state;
            }
        }
        List<AxisAlignedBB> boxes = new ArrayList<>();
        for (int x = MathHelper.floor_double(box.minX); x <= MathHelper.floor_double(box.maxX); x++)
            for (int y = MathHelper.floor_double(box.minY) - 1; y <= MathHelper.floor_double(box.maxY); y++)
                for (int z = MathHelper.floor_double(box.minZ); z <= MathHelper.floor_double(box.maxZ); z++) {
                    if (y < 0 || y >= world.getHeight()) { collision = true; continue; }
                    Block block = world.getBlock(x, y, z);
                    block.addCollisionBoxesToList(world, x, y, z, box, boxes, wanted);
                    if (!boxes.isEmpty()) collision = true;
                    boxes.clear();
                }
        int width = Math.max(1, wanted.getWidthPixels() / 16), height = Math.max(1, wanted.getHeightPixels() / 16);
        int sx = MathHelper.floor_double(wanted.posX - wanted.getWidthPixels() / 32F), sy = MathHelper.floor_double(wanted.posY - wanted.getHeightPixels() / 32F),
            sz = MathHelper.floor_double(wanted.posZ - wanted.getWidthPixels() / 32F);
        boolean supported = true;
        for (int u = 0; u < width; u++) for (int v = 0; v < height; v++) {
            int x = wanted.hangingDirection == 0 || wanted.hangingDirection == 2 ? sx + u : wanted.field_146063_b,
                y = sy + v, z = wanted.hangingDirection == 0 || wanted.hangingDirection == 2 ? wanted.field_146062_d : sz + u;
            if (y < 0 || y >= world.getHeight()) { supported = false; continue; }
            Block block = world.getBlock(x, y, z);
            supported &= block.getMaterial().isSolid();
            support.add(SemanticValue.text(x + "," + y + "," + z + ":" + Block.blockRegistry.getNameForObject(block) + ":" + world.getBlockMetadata(x, y, z)));
        }
        SemanticValue snapshot = SemanticValue.properties(SemanticValue.property("occupants", SemanticValue.list(observed)),
            SemanticValue.property("supports", SemanticValue.list(support)), SemanticValue.property("collision", SemanticValue.bool(collision)));
        if (matched != null && intersecting == 1) snapshot = SemanticFields.with(snapshot, "entity", matched);
        return new Actual(target, matched != null && intersecting == 1 ? target.interpretation.identity : "minecraft:air",
            snapshot, 0, false, supported, Collections.emptyList(), intersecting == 0 && !collision);
    }

    static boolean usable(Entity entity, ForgeConstructionChunks chunks, java.util.function.BooleanSupplier live) {
        if (!live.getAsBoolean()) return false;
        int[] area = region(entity);
        for (int x = area[0]; x <= area[2]; x++) for (int z = area[1]; z <= area[3]; z++)
            if (!chunks.holds(x << 4, z << 4)) return false;
        return true;
    }

    private static Outcome lostOwnership() {
        return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
            "实体通知或受理期间宿主用途已关闭或区块占用释放，保留预扣待核对");
    }

    static Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks,
        java.util.function.BooleanSupplier live) throws IOException {
        if (ForgeVehicleConstruction.accepts(action.target)) return ForgeVehicleConstruction.execute(world, action, chunks, live);
        Actual current = observe(world, action.target, chunks, false);
        if (!current.problem.isEmpty() || !current.replaceable || !current.solidSupport
            || !Objects.equals(current.state, action.expected.state))
            return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), "实体现场已变化，保留现场");
        EntityHanging entity = create(world, action.target);
        if (!usable(entity, chunks, live)) return lostOwnership();
        if (entity instanceof EntityItemFrame) {
            EntityItemFrame frame = (EntityItemFrame) entity;
            SemanticValue item = SemanticFields.get(action.state, "item");
            if (item != null) {
                frame.setDisplayedItem(ForgePlaceableEntityInput.displayedItem(item));
                if (!usable(entity, chunks, live)) return lostOwnership();
            }
            frame.setItemRotation(SemanticFields.integer(action.state, "rotation", 0));
            if (!usable(entity, chunks, live)) return lostOwnership();
        }
        if (!usable(entity, chunks, live)) return lostOwnership();
        boolean accepted = world.spawnEntityInWorld(entity);
        if (!usable(entity, chunks, live)) return lostOwnership();
        if (!accepted) {
            // setter通知与Forge受理事件已经触达世界；false不能证明没有副作用，保留预扣待核对。
            return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
                "宿主未确认实体安装，事件已触达，保留预扣待核对");
        }
        SemanticValue after = observeEntity(entity, action.target.interpretation);
        boolean complete = !entity.isDead && world.getEntityByID(entity.getEntityId()) == entity && action.target.interpretation.comparisonState().equals(after);
        if (!complete) return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
            "实体受理后的身份或完整状态未获确认，保留预扣待核对");
        return new Outcome(Disposition.APPLIED, true, action.materials, Collections.emptyList(), "");
    }
}
