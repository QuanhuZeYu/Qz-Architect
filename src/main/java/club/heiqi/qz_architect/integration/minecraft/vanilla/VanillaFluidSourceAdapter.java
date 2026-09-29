package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.nio.charset.StandardCharsets;

import net.minecraft.block.Block;

import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.fluid.RawContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.integration.minecraft.MinecraftFluidSourceAdapter;

/**
 * 原版流体适配器：只解释原版水/岩浆的静态与动态注册身份，metadata 低 3 位为液面等级、bit 3 为下落。
 *
 * <p>身份一律按注册名判断而不是静态字段恒等：未 bootstrap 或注册表部分就绪时 {@code Blocks.water} 为
 * {@code null}，恒等比较会把任意 {@code null} 方块误判成水源。Mod 流体不套用本 metadata 规则，注册名
 * 不属于原版水/岩浆时一律返回 UNKNOWN 并保留原始身份。</p>
 */
public final class VanillaFluidSourceAdapter implements MinecraftFluidSourceAdapter {
    private static final ContentId WATER = ContentId.parse("minecraft:water");
    private static final ContentId LAVA = ContentId.parse("minecraft:lava");
    private static final ContentId UNKNOWN = ContentId.parse("qz_architect:unknown_fluid");

    @Override public FluidSourceObservation observe(Block block, int metadata) {
        ContentId fluid = fluidId(block);
        if (fluid == null || metadata < 0 || metadata > 15) {
            return FluidSourceObservation.unknown(UNKNOWN,
                "无法把该方块与 metadata 证明为原版流体源", raw(block, metadata));
        }
        StateValue[] state = new StateValue[] { StateValue.integer(metadata) };
        switch (classify(metadata)) {
            case SOURCE: return FluidSourceObservation.source(fluid, state);
            case FALLING: return FluidSourceObservation.falling(fluid, state);
            default: return FluidSourceObservation.flowing(fluid, state);
        }
    }

    /** 原版 BlockLiquid 语义：bit 3 为下落，低 3 位为液面等级，等级 0 才是可证明的源。 */
    public static FluidSourceObservation.Kind classify(int metadata) {
        if (metadata < 0 || metadata > 15) {
            return FluidSourceObservation.Kind.UNKNOWN;
        }
        if ((metadata & 8) != 0) {
            return FluidSourceObservation.Kind.FALLING;
        }
        return (metadata & 7) == 0
            ? FluidSourceObservation.Kind.SOURCE : FluidSourceObservation.Kind.FLOWING;
    }

    /** 只按原版注册名解释水/岩浆的静态与动态身份；其它方块一律不猜。 */
    public static ContentId fluidId(Block block) {
        if (block == null) {
            return null;
        }
        String identity = identity(block);
        if ("minecraft:water".equals(identity) || "minecraft:flowing_water".equals(identity)) {
            return WATER;
        }
        if ("minecraft:lava".equals(identity) || "minecraft:flowing_lava".equals(identity)) {
            return LAVA;
        }
        return null;
    }

    private static String identity(Block block) {
        Object name = Block.blockRegistry.getNameForObject(block);
        return name == null ? null : name.toString();
    }

    private static RawContent raw(Block block, int metadata) {
        String name = identity(block);
        byte[] raw = ((name == null ? "<unregistered>" : name) + "#" + metadata)
            .getBytes(StandardCharsets.UTF_8);
        return RawContent.bytes(raw);
    }
}
