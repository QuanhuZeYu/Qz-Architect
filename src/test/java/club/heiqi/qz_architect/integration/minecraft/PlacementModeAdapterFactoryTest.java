package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.minecraft.world.WorldSettings;

public class PlacementModeAdapterFactoryTest {

    @Test
    public void gameTypeSelectsTheMatchingAdapter() {
        assertTrue(PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.CREATIVE)
            instanceof CreativeModeAdapter);
        assertTrue(PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.ADVENTURE)
            instanceof AdventureModeAdapter);
        assertTrue(PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.SURVIVAL)
            instanceof SurvivalModeAdapter);
        assertTrue(PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.NOT_SET)
            instanceof SurvivalModeAdapter);
    }

    @Test
    public void adaptersAreSharedSingletons() {
        assertSame(CreativeModeAdapter.INSTANCE,
            PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.CREATIVE));
        assertSame(AdventureModeAdapter.INSTANCE,
            PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.ADVENTURE));
        assertSame(SurvivalModeAdapter.INSTANCE,
            PlacementModeAdapterFactory.forGameType(WorldSettings.GameType.SURVIVAL));
    }
}
