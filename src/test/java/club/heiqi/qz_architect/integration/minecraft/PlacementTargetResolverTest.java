package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort.Comparison;

/** 真实冻结贡献快照验证模式剥离的安全先后顺序；不需要构造玩家或世界。 */
public class PlacementTargetResolverTest {
    private static final ContentId ID = ContentId.parse("content_test:host");
    private static final ContentId OWNER = ContentId.parse("target_test:rules");
    private static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("target_test:state"), 0);
    @Test public void survivalAndBudgetUseTheSameOmissionWhileCreativeKeepsDataWithoutPricing() throws Exception {
        try (MinecraftContentRulesTest.HostRegistry host = new MinecraftContentRulesTest.HostRegistry()) {
            int[] classificationCalls = { 0 };
            PlacementTargetResolver resolver = resolver(host, classificationCalls);
            BlueprintContent source = content(data());
            EffectivePlacementTarget creative = resolver.prepare(source, CreativeModeAdapter.INSTANCE).value();
            assertSame(source, creative.getContent());
            assertEquals(Comparison.EXACT_COMPONENT, creative.getComparison());
            assertEquals(0, creative.getOmittedComponents().length);
            EffectivePlacementTarget survival = resolver.prepare(source, SurvivalModeAdapter.INSTANCE).value();
            assertEquals(0, survival.getContent().getComponentCount());
            assertEquals(Comparison.HOST_COMPONENT_PRESENCE, survival.getComparison());
            assertEquals(ComponentData.BLOCK_ENTITY, survival.getOmittedComponents()[0]);
            assertEquals(source.getState(), survival.getContent().getState());
            EffectivePlacementTarget budget = resolver.prepareMaterialBudget(source).value();
            assertEquals(survival.getContent(), budget.getContent());
            assertEquals(survival.getComparison(), budget.getComparison());
            assertEquals(budget.getContent(), resolver.prepare(source, AdventureModeAdapter.INSTANCE).value().getContent());
            assertEquals(4, classificationCalls[0]);
            ContentId[] omitted = survival.getOmittedComponents(); omitted[0] = ID;
            assertEquals(ComponentData.BLOCK_ENTITY, survival.getOmittedComponents()[0]);
            assertFalse(CreativeModeAdapter.INSTANCE.requiresMaterials());
            assertTrue(SurvivalModeAdapter.INSTANCE.requiresMaterials());
            assertTrue(AdventureModeAdapter.INSTANCE.requiresMaterials());
        }
    }
    @Test public void malformedComponentsFailBeforeContainerClassificationInEveryMode() throws Exception {
        try (MinecraftContentRulesTest.HostRegistry host = new MinecraftContentRulesTest.HostRegistry()) {
            int[] classificationCalls = { 0 };
            PlacementTargetResolver resolver = resolver(host, classificationCalls);
            byte[] valid = data().getPayload();
            BlueprintContent bad = content(new ComponentData(ComponentData.BLOCK_ENTITY,
                ComponentData.MINECRAFT_1_7_10_NBT, null, Arrays.copyOf(valid, valid.length + 1)));
            for (PlacementModeAdapter mode : new PlacementModeAdapter[] { CreativeModeAdapter.INSTANCE, SurvivalModeAdapter.INSTANCE, AdventureModeAdapter.INSTANCE }) {
                assertThrows(IOException.class, () -> resolver.prepare(bad, mode));
            }
            assertThrows(IOException.class, () -> resolver.prepareMaterialBudget(bad));
            assertEquals(0, classificationCalls[0]);
        }
    }
    private static PlacementTargetResolver resolver(MinecraftContentRulesTest.HostRegistry host, int[] calls) {
        ContributionRegistry registry = new ContributionRegistry();
        TrustedComponentServices.register(registry);
        registry.register(OWNER, Arrays.<Capability<?>>asList(MinecraftContentCapabilities.RESOLVE, MinecraftContentCapabilities.CLASSIFY,
            MinecraftContentCapabilities.COST), () -> Arrays.asList(
                bind(MinecraftContentCapabilities.RESOLVE, cell -> ConversionResult.supported(new ResolvedBlockState(host.block, 0))),
                bind(MinecraftContentCapabilities.CLASSIFY, (cell, state) -> { calls[0]++; return true; }),
                bind(MinecraftContentCapabilities.COST, (cell, state) -> { throw new AssertionError("准备有效目标不得偷偷执行计价"); })));
        registry.freeze();
        return new PlacementTargetResolver(new MinecraftContentRules(registry.snapshot()));
    }
    private static <T> BoundContribution<T> bind(Capability<T> capability, T value) {
        return new BoundContribution<>(new ContributionDescriptor<>(OWNER, capability, ContentSelection.indexed(Collections.singletonList(ID)),
            SchemaRange.exactly(SCHEMA), 0, "target-policy", ContributionDescriptor.ExecutionDomain.OWNER_THREAD), value);
    }
    private static BlueprintContent content(ComponentData data) {
        return new BlueprintContent(BlueprintState.content(SCHEMA, ID, new ContentId[0], new StateValue[0]), new ComponentData[] { data });
    }
    private static ComponentData data() throws IOException {
        NBTTagCompound fields = new NBTTagCompound(); fields.setString("id", "Furnace"); fields.setShort("BurnTime", (short) 37);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); CompressedStreamTools.write(fields, new DataOutputStream(bytes));
        return new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, bytes.toByteArray());
    }
}
