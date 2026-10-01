package club.heiqi.qz_architect.blueprint.fluid;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;

public class FluidSourceObservationTest {
    private static final ContentId WATER = ContentId.parse("minecraft:water");

    @Test
    public void staticSourceIsReliableAndPreservesState() {
        StateValue[] state = { StateValue.integer(0) };
        FluidSourceObservation observation = FluidSourceObservation.source(WATER, state);

        assertEquals(FluidSourceObservation.Kind.SOURCE, observation.kind());
        assertTrue(observation.isReliableSource());
        assertArrayEquals(state, observation.state());
        state[0] = StateValue.integer(7);
        assertEquals(0, observation.state()[0].getInteger());
    }

    @Test
    public void flowingFluidIsExplicitlyNonSource() {
        FluidSourceObservation observation = FluidSourceObservation.flowing(WATER,
            new StateValue[] { StateValue.integer(4) });

        assertEquals(FluidSourceObservation.Kind.FLOWING, observation.kind());
        assertTrue(!observation.isReliableSource());
    }

    @Test
    public void unknownFluidRetainsCauseAndRawContent() {
        RawContent raw = RawContent.bytes(new byte[] { 1, 2, 3 });
        FluidSourceObservation observation = FluidSourceObservation.unknown(WATER,
            "无法证明为源流体", raw);

        assertEquals(FluidSourceObservation.Kind.UNKNOWN, observation.kind());
        assertEquals("无法证明为源流体", observation.cause());
        assertSame(raw, observation.raw());
    }
}
