package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 只把共同解释声明的有限安装字段写入新实体；完整来源、库存和密码不属于生存安装。 */
final class ForgeBlockInstallation {

    private ForgeBlockInstallation() {}

    static boolean supported(World world, int[] p, ConstructionData.Target target) {
        ConstructionData.Interpretation content = target.interpretation;
        if (content == null || content.state == null) return true;
        String identity = content.identity, attachment = VanillaBlockState.text(content.state, "attachment");
        // 床的两格均须有下方支撑；门和双格植物的上半归实际主成员安装。
        if (identity.equals("minecraft:bed")) return p[1] > 0 && solid(world, p, ForgeDirection.DOWN);
        if (content.hasCompanion && !content.primary()) return true;
        club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind kind = club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts
            .kind(identity);
        // 双格植物沿宿主种植条件验收；耕地顶面并非实心面，不能套用门的支撑规则。
        if (content.hasCompanion && content.primary()
            && kind != club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.PLANT
            && !solid(world, p, ForgeDirection.DOWN)) return false;
        // FIXED 的 attachment 只限定外观姿态；只有真正附着的内容才据此查询支撑面。
        boolean mounted = kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TORCH
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.BUTTON
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.LEVER
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.SKULL;
        if (mounted && attachment != null) {
            ForgeDirection side = direction(attachment);
            if (side == ForgeDirection.UNKNOWN) return false;
            if (kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TORCH
                && side == ForgeDirection.DOWN)
                return p[1] > 0 && world.getBlock(p[0], p[1] - 1, p[2])
                    .canPlaceTorchOnTop(world, p[0], p[1] - 1, p[2]);
            return solid(world, p, side);
        }
        if (identity.equals("minecraft:cake") || identity.equals("minecraft:standing_sign"))
            return solid(world, p, ForgeDirection.DOWN);
        if (identity.equals("minecraft:ladder") || identity.equals("minecraft:wall_sign")) {
            ForgeDirection facing = direction(VanillaBlockState.text(content.state, "facing"));
            return facing != ForgeDirection.UNKNOWN && solid(world, p, facing.getOpposite());
        }
        Block block = (Block) Block.blockRegistry.getObject(identity);
        if (kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TRAPDOOR && block != null) {
            ForgeDirection support = direction(VanillaBlockState.text(content.state, "facing"));
            return support != ForgeDirection.UNKNOWN && block.canPlaceBlockOnSide(
                world,
                p[0],
                p[1],
                p[2],
                support.getOpposite()
                    .ordinal());
        }
        return block == null || block.canPlaceBlockAt(world, p[0], p[1], p[2]);
    }

    private static boolean solid(World world, int[] p, ForgeDirection side) {
        int x = p[0] + side.offsetX, y = p[1] + side.offsetY, z = p[2] + side.offsetZ;
        return y >= 0 && y < world.getHeight()
            && world.getBlock(x, y, z)
                .isSideSolid(world, x, y, z, side.getOpposite());
    }

    private static ForgeDirection direction(String value) {
        if (value == null) return ForgeDirection.UNKNOWN;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) if (side.name()
            .equalsIgnoreCase(value)) return side;
        return ForgeDirection.UNKNOWN;
    }

    static void configure(TileEntity tile, String identity, SemanticValue state, int metadata) throws IOException {
        if (tile == null) throw new IOException("安装主体没有生成声明的方块实体：" + identity);
        NBTTagCompound fresh = new NBTTagCompound();
        tile.writeToNBT(fresh);
        boolean changed = false;
        if (identity.equals("minecraft:flower_pot")) {
            String item = text(state, "pot_item");
            Object value = item == null || item.isEmpty() ? null : Item.itemRegistry.getObject(item);
            if (item != null && !item.isEmpty()
                && (value == null || !(value instanceof Item)
                    || !item.equals(Item.itemRegistry.getNameForObject(value))))
                throw new IOException("花盆目标物品安装能力不可用：" + item);
            fresh.setInteger("Item", value == null ? 0 : Item.getIdFromItem((Item) value));
            fresh.setInteger("Data", number(state, "pot_damage", 0));
            changed = true;
        } else if (identity.equals("minecraft:skull")) {
            fresh.setByte("SkullType", (byte) number(state, "skull_type", 0));
            fresh.setByte("Rot", (byte) number(state, "skull_rotation", 0));
            changed = true;
        } else if (identity.equals("minecraft:noteblock")) {
            fresh.setByte("note", (byte) number(state, "note", 0));
            changed = true;
        }
        if (tile.getClass()
            .getName()
            .startsWith("net.malisis.doors.")
            && (state.propertyValues().containsKey("door_centered") || state.propertyValues().containsKey("door_movement")
                || state.propertyValues().containsKey("door_opening_time") || state.propertyValues().containsKey("door_sound")
                || state.propertyValues().containsKey("door_redstone") || state.propertyValues().containsKey("door_double_door")
                || state.propertyValues().containsKey("door_auto_close_time"))) {
            try {
                Object descriptor = tile.getClass()
                    .getMethod("getDescriptor")
                    .invoke(tile);
                if (descriptor != null) descriptor.getClass()
                    .getMethod("writeNBT", NBTTagCompound.class)
                    .invoke(descriptor, fresh);
            } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException error) {
                throw new IOException("模组门默认描述符不能初始化", error);
            }
            SemanticValue centered = state.propertyValues()
                .get("door_centered");
            if (centered != null) fresh.setBoolean("centered", centered.bits() != 0);
            String movement = text(state, "door_movement");
            if (movement != null) fresh.setString("movement", movement);
            if (state.propertyValues().containsKey("door_opening_time"))
                fresh.setInteger("openingTime", number(state, "door_opening_time", 6));
            String sound = text(state, "door_sound");
            if (sound != null) fresh.setString("sound", sound);
            SemanticValue redstone = state.propertyValues().get("door_redstone"),
                doubleDoor = state.propertyValues().get("door_double_door");
            if (redstone != null) fresh.setBoolean("redstone", redstone.bits() != 0);
            if (doubleDoor != null) fresh.setBoolean("doubleDoor", doubleDoor.bits() != 0);
            if (state.propertyValues().containsKey("door_auto_close_time"))
                fresh.setInteger("autoCloseTime", number(state, "door_auto_close_time", 0));
            // 普通开合归稳定终态；动画时钟和来源供电信号由目标世界继续维护。
            fresh.setInteger("state", (metadata & 4) != 0 ? 2 : 0);
            changed = true;
        }
        if (changed) {
            World world = tile.getWorldObj();
            tile.getBlockType();
            tile.setWorldObj(null);
            try {
                tile.readFromNBT(fresh);
            } finally {
                tile.setWorldObj(world);
            }
            tile.markDirty();
        }
    }

    private static String text(SemanticValue state, String name) {
        SemanticValue value = state.propertyValues()
            .get(name);
        return value != null && value.type == SemanticValue.Type.TEXT ? value.text() : null;
    }

    private static int number(SemanticValue state, String name, int fallback) {
        SemanticValue value = state.propertyValues()
            .get(name);
        return value != null && value.type == SemanticValue.Type.INT ? (int) value.bits() : fallback;
    }
}
