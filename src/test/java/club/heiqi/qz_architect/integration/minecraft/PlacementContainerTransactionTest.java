package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerPolicy;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerReturn;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter;

/** 容器事务在任何扣款前冻结完整消耗与合法返回物；不支持或不匹配的容器零改动拒绝，不丢 B 的余量。 */
public class PlacementContainerTransactionTest {

    static final ContentId WATER = ContentId.parse("minecraft:water");
    static final ContentId UNITS = ContentId.parse("qz_architect:fluid_units");
    static final FluidRequirement ONE_SOURCE = new FluidRequirement(WATER, 1000L, UNITS);
    static final MaterialIdentity WATER_BUCKET = MaterialIdentities.identity("minecraft:water_bucket", 0, null);
    static final MaterialIdentity EMPTY_BUCKET = MaterialIdentities.identity("minecraft:bucket", 0, null);
    static final SettlementRecord.Origin ORIGIN = new SettlementRecord.Origin("minecraft:bucket", "vanilla/1", 3L);
    static final TransferKey KEY = TransferKey.of("unit-5/fluid");

    static Projection projection() {
        return new Projection(9L, "owner", "Owner", 0, 0, 64, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] {1}, 1L);
    }

    @Test
    public void freezingLocksTheWholeConsumptionAndTheLegalReturn() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            ConversionResult<FluidContainerTransaction> frozen = PlacementContainerTransaction.freeze(
                new VanillaFluidContainerAdapter(), WATER_BUCKET, ONE_SOURCE, KEY, ORIGIN);

            assertEquals(frozen.diagnostic(), ConversionResult.Kind.SUPPORTED, frozen.kind());
            FluidContainerTransaction transaction = frozen.value();
            assertEquals(KEY, transaction.key());
            assertEquals(ONE_SOURCE, transaction.requirement());
            assertEquals(WATER_BUCKET, transaction.supply());
            assertEquals(SettlementRecord.LegalReturn.of(EMPTY_BUCKET, 1L), transaction.legalReturn());
        }
    }

    @Test
    public void anUnsupportedContainerIsRejectedWithoutTouchingTheRemainder() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            MaterialIdentity stick = MaterialIdentities.identity("minecraft:stick", 0, null);
            Projection projection = projection();
            projection.getBuffer().deposit(stick, 5L);

            ConversionResult<FluidContainerTransaction> frozen = PlacementContainerTransaction.freeze(
                new VanillaFluidContainerAdapter(), stick, ONE_SOURCE, KEY, ORIGIN);

            assertEquals(ConversionResult.Kind.UNSUPPORTED, frozen.kind());
            assertEquals(5L, projection.getBuffer().amountOf(stick));
            assertTrue(projection.getInventoryLedger().pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void aContainerThatCannotProveTheWholeRequirementIsRejected() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            VanillaFluidContainerAdapter adapter = new VanillaFluidContainerAdapter();
            MaterialIdentity lava = MaterialIdentities.identity("minecraft:lava_bucket", 0, null);

            assertEquals(ConversionResult.Kind.UNSUPPORTED,
                PlacementContainerTransaction.freeze(adapter, lava, ONE_SOURCE, KEY, ORIGIN).kind());
            // 桶是一次性整桶消耗：半桶需求证明不了余量去向，必须在扣款前拒绝。
            assertEquals(ConversionResult.Kind.UNSUPPORTED, PlacementContainerTransaction.freeze(adapter,
                WATER_BUCKET, new FluidRequirement(WATER, 500L, UNITS), KEY, ORIGIN).kind());
            assertEquals(ConversionResult.Kind.UNSUPPORTED, PlacementContainerTransaction.freeze(adapter,
                MaterialIdentities.identity("minecraft:unregistered", 0, null), ONE_SOURCE, KEY, ORIGIN).kind());
        }
    }

    @Test
    public void theVanillaReturnIsTheEmptyBucketAndNothingElse() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            VanillaFluidContainerAdapter adapter = new VanillaFluidContainerAdapter();
            FluidContainerAction action = FluidContainerPolicy.consume(FluidContainerOffer.consumable(
                ContentId.parse("minecraft:bucket"), WATER, 1000L, FluidContainerReturn.none()), ONE_SOURCE);
            assertEquals(null, adapter.legalReturn(action));
            FluidContainerAction partial = FluidContainerPolicy.consume(new FluidContainerOffer(
                ContentId.parse("minecraft:bucket"), WATER, 3000L, FluidContainerOffer.ContainerKind.REUSABLE,
                FluidContainerReturn.none()), ONE_SOURCE);
            assertThrows(IllegalArgumentException.class, () -> adapter.legalReturn(partial));
        }
    }

    @Test
    public void aTransactionOnlyFreezesTermsThatAgreeWithEachOther() {
        FluidContainerAction action = FluidContainerPolicy.consume(FluidContainerOffer.consumable(
            ContentId.parse("minecraft:bucket"), WATER, 1000L,
            FluidContainerReturn.empty(ContentId.parse("minecraft:bucket"))), ONE_SOURCE);

        FluidContainerTransaction transaction = FluidContainerTransaction.of(KEY, ONE_SOURCE, action, WATER_BUCKET,
            EMPTY_BUCKET, ORIGIN);
        assertTrue(transaction.legalReturn().isPresent());
        assertThrows(IllegalArgumentException.class, () -> FluidContainerTransaction.of(KEY,
            new FluidRequirement(ContentId.parse("minecraft:lava"), 1000L, UNITS), action, WATER_BUCKET,
            EMPTY_BUCKET, ORIGIN));
        assertThrows("合法返回物不能被省略", IllegalArgumentException.class,
            () -> FluidContainerTransaction.of(KEY, ONE_SOURCE, action, WATER_BUCKET, null, ORIGIN));
        FluidContainerAction consumedWhole = FluidContainerPolicy.consume(FluidContainerOffer.consumable(
            ContentId.parse("minecraft:bucket"), WATER, 1000L, FluidContainerReturn.none()), ONE_SOURCE);
        assertThrows("没有返回物时不能虚构一个", IllegalArgumentException.class,
            () -> FluidContainerTransaction.of(KEY, ONE_SOURCE, consumedWhole, WATER_BUCKET, EMPTY_BUCKET, ORIGIN));
        assertFalse(FluidContainerTransaction.of(KEY, ONE_SOURCE, consumedWhole, WATER_BUCKET, null, ORIGIN)
            .legalReturn().isPresent());
    }
}
