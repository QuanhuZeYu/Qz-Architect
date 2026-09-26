package club.heiqi.qz_architect.integration.minecraft;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Map;
import java.util.LinkedHashMap;
import club.heiqi.qz_architect.blueprint.model.ContentId;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * Exact vanilla block classification used by the legacy metadata adapter.
 *
 * <p>目录由 {@code Blocks} 的已注册方块身份构成；注册表未初始化时目录只含 null 身份，因此分类结论
 * 只能在实机或带注册表的构建里验证，纯 JVM 只覆盖“非注册表方块按 MOD_PASSTHROUGH 透传”。
 */
public final class VanillaBlockCatalog {

    private static volatile Set<Block> vanillaBlocks;

    enum Kind {
        ROTATED_PILLAR,
        STAIRS,
        DOOR,
        DOUBLE_PLANT,
        DISPENSER,
        HOPPER,
        HORIZONTAL_FACING,
        HORIZONTAL_DIRECTION,
        WALL_FACING,
        STANDING_YAW,
        TORCH_ATTACHMENT,
        BUTTON_ATTACHMENT,
        TRAPDOOR,
        SLAB,
        QUARTZ_AXIS,
        ANVIL_AXIS,
        VINE_ATTACHMENTS,
        RAIL,
        BED,
        LEVER,
        PISTON_BASE,
        PISTON_HEAD,
        PORTAL_AXIS,
        HUGE_MUSHROOM,
        SKULL,
        INVARIANT,
        PENDING_ORIENTATION,
        MOD_PASSTHROUGH
    }

    private VanillaBlockCatalog() {}

    static Kind kindOf(Block block) {
        if (block == Blocks.log || block == Blocks.log2 || block == Blocks.hay_block) {
            return Kind.ROTATED_PILLAR;
        }
        if (isVanillaStairs(block)) {
            return Kind.STAIRS;
        }
        if (block == Blocks.wooden_door || block == Blocks.iron_door) {
            return Kind.DOOR;
        }
        if (block == Blocks.double_plant) {
            return Kind.DOUBLE_PLANT;
        }
        if (block == Blocks.dispenser || block == Blocks.dropper) {
            return Kind.DISPENSER;
        }
        if (block == Blocks.hopper) {
            return Kind.HOPPER;
        }
        if (block == Blocks.chest || block == Blocks.trapped_chest
            || block == Blocks.furnace || block == Blocks.lit_furnace) {
            return Kind.HORIZONTAL_FACING;
        }
        if (block == Blocks.pumpkin || block == Blocks.lit_pumpkin
            || block == Blocks.fence_gate
            || block == Blocks.unpowered_repeater || block == Blocks.powered_repeater
            || block == Blocks.unpowered_comparator || block == Blocks.powered_comparator
            || block == Blocks.end_portal_frame || block == Blocks.cocoa
            || block == Blocks.tripwire_hook) {
            return Kind.HORIZONTAL_DIRECTION;
        }
        if (block == Blocks.ladder || block == Blocks.wall_sign || block == Blocks.ender_chest) {
            return Kind.WALL_FACING;
        }
        if (block == Blocks.standing_sign) {
            return Kind.STANDING_YAW;
        }
        if (block == Blocks.torch || block == Blocks.unlit_redstone_torch || block == Blocks.redstone_torch) {
            return Kind.TORCH_ATTACHMENT;
        }
        if (block == Blocks.stone_button || block == Blocks.wooden_button) {
            return Kind.BUTTON_ATTACHMENT;
        }
        if (block == Blocks.trapdoor) {
            return Kind.TRAPDOOR;
        }
        if (block == Blocks.stone_slab || block == Blocks.wooden_slab) {
            return Kind.SLAB;
        }
        if (block == Blocks.quartz_block) {
            return Kind.QUARTZ_AXIS;
        }
        if (block == Blocks.anvil) {
            return Kind.ANVIL_AXIS;
        }
        if (block == Blocks.vine) {
            return Kind.VINE_ATTACHMENTS;
        }
        if (block == Blocks.rail || block == Blocks.golden_rail
            || block == Blocks.detector_rail || block == Blocks.activator_rail) {
            return Kind.RAIL;
        }
        if (block == Blocks.bed) return Kind.BED;
        if (block == Blocks.lever) return Kind.LEVER;
        if (block == Blocks.piston || block == Blocks.sticky_piston) return Kind.PISTON_BASE;
        if (block == Blocks.piston_head) return Kind.PISTON_HEAD;
        if (block == Blocks.portal) return Kind.PORTAL_AXIS;
        if (block == Blocks.brown_mushroom_block || block == Blocks.red_mushroom_block) {
            return Kind.HUGE_MUSHROOM;
        }
        if (block == Blocks.skull) return Kind.SKULL;
        if (!isVanilla(block)) {
            return Kind.MOD_PASSTHROUGH;
        }
        return hasPendingOrientationCodec(block) ? Kind.PENDING_ORIENTATION : Kind.INVARIANT;
    }

    static boolean isVanilla(Block block) {
        if (block == null) return false;
        Set<Block> identities = vanillaBlocks;
        if (identities == null) {
            identities = collectVanillaBlocks();
            // 尚未就绪的观察不能成为永久目录；下一次绑定重新观察。
            if (!identities.isEmpty() && !identities.contains(null)) vanillaBlocks = identities;
        }
        return identities.contains(block);
    }

    static boolean canPassOpaque(Block block, int metadata) {
        Kind kind = kindOf(block);
        return kind == Kind.INVARIANT
            || kind == Kind.MOD_PASSTHROUGH
            || kind == Kind.QUARTZ_AXIS && (metadata == 0 || metadata == 1)
            || kind == Kind.HUGE_MUSHROOM
                && (metadata == 0 || metadata >= 11 && metadata <= 15);
    }

    private static boolean isVanillaStairs(Block block) {
        return block == Blocks.oak_stairs
            || block == Blocks.stone_stairs
            || block == Blocks.brick_stairs
            || block == Blocks.stone_brick_stairs
            || block == Blocks.nether_brick_stairs
            || block == Blocks.sandstone_stairs
            || block == Blocks.spruce_stairs
            || block == Blocks.birch_stairs
            || block == Blocks.jungle_stairs
            || block == Blocks.quartz_stairs
            || block == Blocks.acacia_stairs
            || block == Blocks.dark_oak_stairs;
    }

    private static boolean hasPendingOrientationCodec(Block block) {
        return block == Blocks.piston_extension;
    }

    /** 原版字段与注册名在 1.7.10 一一对应；值必须再与绑定注册表按对象身份核对。 */
    public static Map<ContentId, Block> identities() {
        Map<ContentId, Block> result = new LinkedHashMap<>();
        try {
            for (Field field : Blocks.class.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) && Block.class.isAssignableFrom(field.getType())) {
                    result.put(ContentId.parse("minecraft:" + field.getName()), (Block) field.get(null));
                }
            }
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("Cannot observe vanilla identities", exception);
        }
        return Collections.unmodifiableMap(result);
    }

    private static Set<Block> collectVanillaBlocks() {
        Set<Block> blocks = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        try {
            for (Field field : Blocks.class.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) && Block.class.isAssignableFrom(field.getType())) {
                    blocks.add((Block) field.get(null));
                }
            }
        } catch (IllegalAccessException exception) {
            throw new ExceptionInInitializerError(exception);
        }
        return Collections.unmodifiableSet(blocks);
    }
}
