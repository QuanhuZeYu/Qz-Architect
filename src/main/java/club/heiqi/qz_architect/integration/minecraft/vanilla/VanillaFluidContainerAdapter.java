package club.heiqi.qz_architect.integration.minecraft.vanilla;

import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerPolicy;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerReturn;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftFluidContainerAdapter;

/**
 * 原版桶适配器：水桶与岩浆桶各可靠提供 1000 单位流体，消耗后返回空桶。
 *
 * <p>身份按注册名判断（未 bootstrap 时 {@code Items.water_bucket} 为 {@code null}，恒等比较会失效）；
 * 桶是 CONSUMABLE，一次性消耗整桶，因此任何部分需求都在副作用前被拒绝，不会把余量当空气丢弃。</p>
 */
public final class VanillaFluidContainerAdapter implements MinecraftFluidContainerAdapter {
    /** 容器独立于方块目录注册，整份事务按当前规则快照选取。 */
    public static void register(ContributionRegistry registry) {
        registry.register(contributionId(),
            MinecraftContentCapabilities.FLUID_CONTAINER,
            VanillaFluidContainerAdapter::binding);
    }

    public static ContentId contributionId() { return ContentId.parse("qz_architect:vanilla_fluid_containers"); }

    public static BoundContribution<MinecraftFluidContainerAdapter> binding() {
        return new BoundContribution<>(
            new ContributionDescriptor<>(contributionId(),
                MinecraftContentCapabilities.FLUID_CONTAINER,
                ContentSelection.indexed(Arrays.asList(
                    ContentId.parse("minecraft:water_bucket"), ContentId.parse("minecraft:lava_bucket"))),
                SchemaRange.exactly(
                    MinecraftContentCapabilities.OBSERVATION),
                0, "vanilla-fluid-container-v1",
                ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
            new VanillaFluidContainerAdapter());
    }

    @Override public List<MaterialIdentity> supplyCandidates(FluidRequirement requirement) {
        if (requirement.units() != BUCKET_UNITS) return Collections.emptyList();
        String item = WATER.equals(requirement.fluid()) ? "minecraft:water_bucket"
            : LAVA.equals(requirement.fluid()) ? "minecraft:lava_bucket" : null;
        return item == null ? Collections.emptyList()
            : Collections.singletonList(MaterialIdentities.identity(item, 0, null));
    }

    private static final ContentId WATER = ContentId.parse("minecraft:water");
    private static final ContentId LAVA = ContentId.parse("minecraft:lava");
    private static final ContentId BUCKET = ContentId.parse("minecraft:bucket");
    private static final ContentId UNKNOWN = ContentId.parse("qz_architect:unknown_container");
    /** 一桶 = 一个源方块 = 1000 流体单位；材料计价与容器供料共用这一口径。 */
    static final long BUCKET_UNITS = 1000L;

    @Override public FluidContainerOffer inspect(ItemStack stack, EnvironmentManifest target) {
        if (stack == null || stack.getItem() == null) {
            return FluidContainerOffer.unsupported(UNKNOWN, UNKNOWN, "容器为空或没有物品身份");
        }
        String identity = identity(stack.getItem());
        if ("minecraft:water_bucket".equals(identity)) {
            return FluidContainerOffer.consumable(BUCKET, WATER, BUCKET_UNITS,
                FluidContainerReturn.empty(BUCKET));
        }
        if ("minecraft:lava_bucket".equals(identity)) {
            return FluidContainerOffer.consumable(BUCKET, LAVA, BUCKET_UNITS,
                FluidContainerReturn.empty(BUCKET));
        }
        if (identity == null) {
            return FluidContainerOffer.unsupported(UNKNOWN, UNKNOWN, "容器物品没有注册身份");
        }
        return FluidContainerOffer.unsupported(UNKNOWN, UNKNOWN, "原版适配器不支持该容器: " + identity);
    }

    @Override public FluidContainerAction consume(ItemStack stack, FluidRequirement requirement) {
        return FluidContainerPolicy.consume(inspect(stack, EnvironmentManifest.unknown()), requirement);
    }

    /** 倒空的桶是唯一合法返回物，按注册名入账（无 damage、无 NBT）；部分充填不属于原版桶语义。 */
    @Override public MaterialIdentity legalReturn(FluidContainerAction action) {
        FluidContainerReturn declared = action.returnValue();
        switch (declared.kind()) {
            case NONE: return null;
            case EMPTY: return MaterialIdentities.identity(declared.container().toString(), 0, null);
            default: throw new IllegalArgumentException("原版桶不产生部分充填的返回物: " + declared.kind());
        }
    }

    private static String identity(Item item) {
        Object name = Item.itemRegistry.getNameForObject(item);
        return name == null ? null : name.toString();
    }
}
