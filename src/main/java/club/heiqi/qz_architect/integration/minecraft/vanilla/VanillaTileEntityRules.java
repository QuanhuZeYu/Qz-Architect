package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;

/** 原版持久字段规则；不把未序列化的动画、计划刻或玩家背包宣称为可恢复数据。 */
public final class VanillaTileEntityRules {
    // 由 TileEntity 的实际注册名索引；Airportal 不携带额外持久字段。
    private static final Set<String> ENTITIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "Chest", "Hopper", "Furnace", "Trap", "Dropper", "Cauldron", "Sign", "Skull", "Music", "RecordPlayer",
        "FlowerPot", "EnchantTable", "Beacon", "MobSpawner", "Comparator", "DLDetector", "Control", "EnderChest", "Airportal", "Piston")));
    private VanillaTileEntityRules() { }
    public static VanillaComponentRule forEntityId(String entityId, MinecraftTileEntityDataAdapter trusted) {
        if (!ENTITIES.contains(entityId)) return null;
        return (source, target, transform) -> transform(entityId, trusted, source, target, transform);
    }
    /**
     * 该原版身份是否声明了 TileEntity 组件所有权。
     *
     * <p>捕获侧的判定依据：未声明的身份不得把位置上恰好存在的任意 NBT 收成自己的组件
     * （那属于他人载荷，既不是本身份的可恢复数据，也不是可证明的组件）。</p>
     */
    public static boolean ownsComponents(ContentId id) {
        return entityIdFor(id) != null;
    }

    public static VanillaComponentRule forBlock(ContentId id, MinecraftTileEntityDataAdapter trusted) {
        String entity = entityIdFor(id);
        if (entity != null) return forEntityId(entity, trusted);
        return (source, target, transform) -> source.getComponentCount() == 0
            ? ConversionResult.supported(source.getComponents()) : ConversionResult.unsupported("该原版身份不接受组件: " + id);
    }
    public static String entityIdFor(ContentId id) {
        if (!"minecraft".equals(id.getNamespace())) return null;
        switch (id.getPath()) {
            case "chest": case "trapped_chest": return "Chest";
            case "hopper": return "Hopper";
            case "furnace": case "lit_furnace": return "Furnace";
            case "dispenser": return "Trap";
            case "dropper": return "Dropper";
            case "brewing_stand": return "Cauldron";
            case "standing_sign": case "wall_sign": return "Sign";
            case "skull": return "Skull";
            case "noteblock": return "Music";
            case "jukebox": return "RecordPlayer";
            case "flower_pot": return "FlowerPot";
            case "enchanting_table": return "EnchantTable";
            case "beacon": return "Beacon";
            case "mob_spawner": return "MobSpawner";
            case "unpowered_comparator": case "powered_comparator": return "Comparator";
            case "daylight_detector": return "DLDetector";
            case "command_block": return "Control";
            case "ender_chest": return "EnderChest";
            case "end_portal": return "Airportal";
            case "piston_extension": return "Piston";
            default: return null;
        }
    }
    /** 容器门控只覆盖可克隆的物品栏；花盆和唱片属于计价后恢复的附载物品。 */
    public static boolean isContainer(ContentId id) {
        if (!"minecraft".equals(id.getNamespace())) return false;
        switch (id.getPath()) {
            case "chest": case "trapped_chest": case "furnace": case "lit_furnace": case "dispenser":
            case "dropper": case "hopper": case "brewing_stand": case "ender_chest": return true;
            default: return false;
        }
    }
    private static ConversionResult<ComponentData[]> transform(String entity, MinecraftTileEntityDataAdapter trusted,
        BlueprintContent source, BlueprintState target, OrthogonalTransform transform) throws IOException {
        if (source.getComponentCount() != 1) return ConversionResult.unsupported("原版 " + entity + " 需要且只接受其持久组件");
        ComponentData data = source.getComponents()[0];
        NBTTagCompound fields = trusted.readFields(data);
        if (!entity.equals(fields.getString("id")) || !entity.equals(entityIdFor(source.getState().getType()))
            || !source.getState().getType().equals(target.getType())) {
            return ConversionResult.unsupported("持久实体与方块身份不一致: " + entity);
        }
        if (entity.equals("Piston")) {
            if (!fields.hasKey("blockId", 3) || !fields.hasKey("blockData", 3) || !fields.hasKey("facing", 3)
                || !fields.hasKey("progress", 5) || !fields.hasKey("extending", 1)
                || fields.getInteger("blockId") <= 0 || fields.getInteger("blockData") < 0 || fields.getInteger("blockData") > 15
                || fields.getInteger("facing") < 0 || fields.getInteger("facing") > 5
                || !Float.isFinite(fields.getFloat("progress")) || fields.getFloat("progress") < 0 || fields.getFloat("progress") > 1) {
                return ConversionResult.unsupported("动态活塞的嵌套方块、方向或进度不合法");
            }
            return ConversionResult.unsupported("动态活塞缺少相邻成员、碰撞实体及本次运动上下文，无法可靠续接进度");
        }
        if (entity.equals("Skull")) {
            VanillaStateRule skullStates = AttachmentFamily.ruleFor(source.getState().getType());
            if (skullStates == null) return ConversionResult.unsupported("头颅状态族未注册");
            int from = skullStates.metadata(source.getState()) & 7;
            int to = skullStates.metadata(target) & 7;
            if (from < 1 || from > 5 || to < 1 || to > 5 || (from == 1) != (to == 1)) {
                return ConversionResult.unsupported("头颅地面/墙面角色无法表达该变换");
            }
            Integer rotation = from == 1 ? Integer.valueOf(fields.getByte("Rot") & 255) : null;
            if (from == 1 && transform.transformDirection(club.heiqi.qz_architect.blueprint.model.StateValue.Direction.UP)
                != club.heiqi.qz_architect.blueprint.model.StateValue.Direction.UP) {
                return ConversionResult.unsupported("头颅地面旋转要求保持竖直");
            }
            Integer mapped = rotation == null ? null : Integer.valueOf((int)((transform.transformDiscreteYaw(16, (rotation + 8) & 15) + 8) & 15));
            return ConversionResult.supported(new ComponentData[] { transformSkull(trusted, data, rotation, mapped) });
        }
        // 告示牌文本、燃烧/烹饪/酿造/传输计数、容器物品、音高、唱片/花盆、信标选择、命令及比较器输出
        // 都是非空间持久字段。模式门控统一在安全解析以后处理；这里不私自清掉容器内容。
        return ConversionResult.supported(new ComponentData[] { trusted.writeFields(data, fields) });
    }
    /** 旧宿主桥的兼容入口与新组件规则共用同一份头颅字段解释。 */
    public static ComponentData transformSkull(MinecraftTileEntityDataAdapter trusted, ComponentData data,
        Integer sourceRotation, Integer targetRotation) throws IOException {
        if (data == null) throw new IOException("Skull transform requires TileEntity NBT");
        NBTTagCompound nbt = trusted.readFields(data);
        if (!"Skull".equals(nbt.getString("id")) || !nbt.hasKey("SkullType", 1) || !nbt.hasKey("Rot", 1)) {
            throw new IOException("Skull TileEntity NBT is missing its canonical fields");
        }
        int type = nbt.getByte("SkullType") & 255, rotation = nbt.getByte("Rot") & 255;
        if (type > 4 || rotation > 15) throw new IOException("Skull TileEntity NBT has an invalid type or rotation");
        if (sourceRotation == null) {
            if (targetRotation != null) throw new IOException("Wall skull cannot transform into a floor skull");
        } else {
            if (sourceRotation < 0 || sourceRotation > 15 || rotation != sourceRotation) throw new IOException("Skull semantic yaw does not match TileEntity rotation");
            if (targetRotation == null) throw new IOException("Floor skull cannot transform into a wall skull");
            if (targetRotation < 0 || targetRotation > 15) throw new IOException("Skull target rotation is outside 0..15");
            nbt.setByte("Rot", targetRotation.byteValue());
        }
        return trusted.writeFields(data, nbt);
    }
}
