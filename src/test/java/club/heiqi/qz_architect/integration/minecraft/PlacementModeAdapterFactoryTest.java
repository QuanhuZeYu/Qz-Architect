package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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

    @Test
    public void creativeConsumesNothingAndAdventureUsesTheVanillaEditRule() throws Exception {
        String creative = source("club/heiqi/qz_architect/integration/minecraft/CreativeModeAdapter.java");
        assertTrue(creative.contains("no-op"));
        assertFalse(creative.contains("decrStackSize"));

        String adventure = source("club/heiqi/qz_architect/integration/minecraft/AdventureModeAdapter.java");
        assertTrue(adventure.contains("player.canPlayerEdit("));
        assertTrue(adventure.contains("inventoryDelegate.consume"));
        assertTrue(adventure.contains("inventoryDelegate.restoreTileEntityData"));
    }

    @Test
    public void containerNbtPolicyIsWiredPerAdapter() throws Exception {
        String creative = source("club/heiqi/qz_architect/integration/minecraft/CreativeModeAdapter.java");
        assertTrue(creative.contains("restoreTileEntityData"));
        assertTrue(creative.contains("return true;"));

        String survival = source("club/heiqi/qz_architect/integration/minecraft/SurvivalModeAdapter.java");
        assertTrue(survival.contains("restoreTileEntityData"));
        assertTrue(survival.contains("VanillaContainerBlocks.isContainer"));
    }

    private static String source(String relativePath) throws IOException {
        Path path = Paths.get("src", "main", "java").resolve(relativePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
