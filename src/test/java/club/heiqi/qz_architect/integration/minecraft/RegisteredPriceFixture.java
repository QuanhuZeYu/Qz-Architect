package club.heiqi.qz_architect.integration.minecraft;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 用真实注册身份和贡献快照驱动作业计价；退出时恢复全局物品注册表。 */
public final class RegisteredPriceFixture implements AutoCloseable {
    public final Item first = new Item();
    public final Item second = new Item();
    public final MaterialPrice price;
    public final PlacementItemCostResolver resolver;
    private final Object original;

    public RegisteredPriceFixture() throws Exception { this(true); }

    public RegisteredPriceFixture(boolean includeSecond) throws Exception {
        original = fresh();
        copy(original, Item.itemRegistry);
        try {
            copy(Item.itemRegistry, fresh());
            Method add = FMLControlledNamespacedRegistry.class.getDeclaredMethod("addObjectRaw", int.class, String.class, Object.class);
            add.setAccessible(true);
            add.invoke(Item.itemRegistry, 4096, "price_test:first", first);
            add.invoke(Item.itemRegistry, 4097, "price_test:second", second);
            price = includeSecond ? MaterialPrice.ofItems(Arrays.asList(RequiredItemStack.ofItemTag(first, 0, 2, null),
                RequiredItemStack.ofItemTag(second, 0, 3, null))) : MaterialPrice.of(first, 0, 2, null);
            ContributionRegistry registry = new ContributionRegistry();
            MinecraftContributions.registerVanilla(registry);
            bind(registry, MinecraftContentCapabilities.COST, (content, state) -> ConversionResult.supported(price));
            bind(registry, MinecraftContentCapabilities.CLASSIFY, (content, state) -> false);
            registry.freeze();
            resolver = new PlacementItemCostResolver(new MinecraftContentRules(registry.snapshot()));
        } catch (Exception failure) {
            copy(Item.itemRegistry, original);
            throw failure;
        }
    }
    private static <T> void bind(ContributionRegistry registry, Capability<T> capability, T implementation) {
        ContentId owner = ContentId.parse("price_test:provider");
        registry.register(owner, capability, () -> new BoundContribution<T>(new ContributionDescriptor<T>(owner,
            capability, ContentSelection.indexed(Collections.singletonList(ContentId.parse("qz_architect:probe"))),
            SchemaRange.exactly(LegacyBlockStateEncoding.SCHEMA), 10, "two-items-2-and-3",
            ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation));
    }
    private static Object fresh() throws Exception {
        Constructor<?> c = FMLControlledNamespacedRegistry.class.getDeclaredConstructor(String.class, int.class, int.class, Class.class, char.class);
        c.setAccessible(true);
        return c.newInstance(null, 31999, 4096, Item.class, (char) 2);
    }
    private static void copy(Object target, Object source) throws Exception {
        Method method = FMLControlledNamespacedRegistry.class.getDeclaredMethod("set", FMLControlledNamespacedRegistry.class);
        method.setAccessible(true);
        method.invoke(target, source);
    }
    @Override public void close() throws Exception { copy(Item.itemRegistry, original); }
}
