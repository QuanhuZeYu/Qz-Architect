package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

public class LegacyBlockStateAdapterTest {

    private final LegacyBlockStateAdapter adapter = new LegacyBlockStateAdapter();

    @Test
    public void everyPublicVanillaBlockFieldIsClassifiedAsVanilla() throws Exception {
        for (Field field : Blocks.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && Block.class.isAssignableFrom(field.getType())) {
                Block block = (Block) field.get(null);
                assertTrue(field.getName(), VanillaBlockCatalog.isVanilla(block));
                assertFalse(field.getName(),
                    VanillaBlockCatalog.kindOf(block) == VanillaBlockCatalog.Kind.MOD_PASSTHROUGH);
            }
        }
    }

    @Test
    public void exactCatalogDoesNotTreatArbitraryBlocksAsVanillaSubtypes() {
        Block unregisteredModBlock = new Block(Material.rock) {};
        assertEquals(VanillaBlockCatalog.Kind.MOD_PASSTHROUGH,
            VanillaBlockCatalog.kindOf(unregisteredModBlock));
        assertTrue(VanillaBlockCatalog.canPassOpaque(unregisteredModBlock, 15));
    }

    @Test
    public void invariantVanillaMetadataPassesThroughAnyTransform() throws Exception {
        BlueprintState stone = LegacyBlockStateEncoding.opaque(ContentId.parse("minecraft:stone"), 7);
        LegacyBlockStateAdapter.TransformResult result = adapter.transform(
            stone,
            null,
            OrthogonalTransform.quarterTurnX());

        assertTrue(result.isSupported());
        assertEquals(stone, result.getState());
        assertEquals(7, adapter.resolve(result.getState()).getMetadata());
    }

    @Test
    public void pendingVanillaOrientationDoesNotSilentlyPassRawMetadata() throws Exception {
        BlueprintState bed = LegacyBlockStateEncoding.opaque(ContentId.parse("minecraft:bed"), 0);
        assertFalse(adapter.transform(bed, null, OrthogonalTransform.quarterTurnY()).isSupported());
    }

    @Test
    public void horizontalDirectionPreservesNonDirectionBits() throws Exception {
        BlueprintState repeater = semantic(
            "minecraft:unpowered_repeater",
            12,
            new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.SOUTH),
                StateValue.direction(StateValue.Direction.UP) });

        LegacyBlockStateAdapter.TransformResult result = adapter.transform(
            repeater,
            null,
            OrthogonalTransform.quarterTurnY());
        assertTrue(result.isSupported());
        assertEquals(13, adapter.resolve(result.getState()).getMetadata());
    }

    @Test
    public void signSlabAndVineUseTheirSemanticDomains() throws Exception {
        BlueprintState sign = semantic(
            "minecraft:standing_sign",
            0,
            new ContentId[] { LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.UP),
                StateValue.discreteYaw(16L, 0L) });
        assertEquals(4, adapter.resolve(adapter.transform(
            sign,
            null,
            OrthogonalTransform.quarterTurnY()).getState()).getMetadata());

        BlueprintState slab = semantic(
            "minecraft:stone_slab",
            3,
            new ContentId[] { LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] { StateValue.direction(StateValue.Direction.UP) });
        assertEquals(11, adapter.resolve(adapter.transform(
            slab,
            null,
            OrthogonalTransform.mirrorY()).getState()).getMetadata());

        BlueprintState vine = semantic(
            "minecraft:vine",
            8,
            new ContentId[] { LegacyBlockStateEncoding.ATTACHMENTS, LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.directionSet(1 << StateValue.Direction.EAST.getCode()),
                StateValue.direction(StateValue.Direction.UP) });
        assertEquals(2, adapter.resolve(adapter.transform(
            vine,
            null,
            OrthogonalTransform.mirrorX()).getState()).getMetadata());
    }

    @Test
    public void railConnectionsAndAscendingDirectionTransformTogether() throws Exception {
        BlueprintState ascendingEast = semantic(
            "minecraft:golden_rail",
            10,
            new ContentId[] {
                LegacyBlockStateEncoding.ASCENDING,
                LegacyBlockStateEncoding.CONNECTIONS,
                LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.EAST),
                StateValue.directionSet(
                    1 << StateValue.Direction.WEST.getCode() | 1 << StateValue.Direction.EAST.getCode()),
                StateValue.direction(StateValue.Direction.UP) });

        assertEquals(13, adapter.resolve(adapter.transform(
            ascendingEast,
            null,
            OrthogonalTransform.quarterTurnY()).getState()).getMetadata());

        BlueprintState southEastCurve = semantic(
            "minecraft:rail",
            6,
            new ContentId[] {
                LegacyBlockStateEncoding.ASCENDING,
                LegacyBlockStateEncoding.CONNECTIONS,
                LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.DOWN),
                StateValue.directionSet(
                    1 << StateValue.Direction.SOUTH.getCode() | 1 << StateValue.Direction.EAST.getCode()),
                StateValue.direction(StateValue.Direction.UP) });
        assertEquals(7, adapter.resolve(adapter.transform(
            southEastCurve,
            null,
            OrthogonalTransform.mirrorX()).getState()).getMetadata());
    }

    @Test
    public void identityTransformStillRejectsIllegalSemanticPose() {
        BlueprintState chestFacingUp = semantic(
            "minecraft:chest",
            2,
            new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.UP),
                StateValue.direction(StateValue.Direction.UP) });

        assertThrows(Exception.class,
            () -> adapter.transform(chestFacingUp, null, OrthogonalTransform.identity()));

        BlueprintState chestRawMismatch = semantic(
            "minecraft:chest",
            2,
            new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.SOUTH),
                StateValue.direction(StateValue.Direction.UP) });
        assertThrows(Exception.class,
            () -> adapter.transform(chestRawMismatch, null, OrthogonalTransform.identity()));
    }

    @Test
    public void limitedBedLeverPistonPortalAndMushroomTransformsAreExplicit() throws Exception {
        BlueprintState bedFoot = semantic(
            "minecraft:bed",
            0,
            new ContentId[] {
                LegacyBlockStateEncoding.FACING,
                LegacyBlockStateEncoding.OCCUPIED,
                LegacyBlockStateEncoding.PART,
                LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.SOUTH),
                StateValue.booleanValue(false),
                StateValue.token("foot"),
                StateValue.direction(StateValue.Direction.UP) });
        assertEquals(1, adapter.resolve(adapter.transform(
            bedFoot, null, OrthogonalTransform.quarterTurnY()).getState()).getMetadata());
        assertEquals(1, adapter.compositePartnerOffset(bedFoot)[2]);
        BlueprintState bedHead = semantic(
            "minecraft:bed",
            8,
            new ContentId[] {
                LegacyBlockStateEncoding.FACING,
                LegacyBlockStateEncoding.OCCUPIED,
                LegacyBlockStateEncoding.PART,
                LegacyBlockStateEncoding.UPRIGHT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.SOUTH),
                StateValue.booleanValue(false),
                StateValue.token("head"),
                StateValue.direction(StateValue.Direction.UP) });
        assertEquals(-1, adapter.compositePartnerOffset(bedHead)[2]);
        assertTrue(adapter.isCompatibleCompositePair(bedFoot, bedHead));

        BlueprintState floorLever = semantic(
            "minecraft:lever",
            5,
            new ContentId[] { LegacyBlockStateEncoding.LEAN, LegacyBlockStateEncoding.SUPPORT },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.SOUTH),
                StateValue.direction(StateValue.Direction.DOWN) });
        assertEquals(4, adapter.resolve(adapter.transform(
            floorLever, null, OrthogonalTransform.quarterTurnX()).getState()).getMetadata());

        BlueprintState extendedPiston = semantic(
            "minecraft:piston",
            9,
            new ContentId[] { LegacyBlockStateEncoding.EXTENDED, LegacyBlockStateEncoding.FACING },
            new StateValue[] {
                StateValue.booleanValue(true),
                StateValue.direction(StateValue.Direction.UP) });
        assertFalse(adapter.transform(
            extendedPiston, null, OrthogonalTransform.quarterTurnX()).isSupported());
        assertFalse(adapter.transform(
            extendedPiston, null, OrthogonalTransform.identity()).isSupported());
        BlueprintState pistonHead = semantic(
            "minecraft:piston_head",
            1,
            new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.STICKY },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.UP),
                StateValue.booleanValue(false) });
        assertTrue(adapter.isCompatibleCompositePair(extendedPiston, pistonHead));
        assertEquals(-1, adapter.compositePartnerOffset(pistonHead)[1]);
        assertFalse(adapter.transform(
            pistonHead, null, OrthogonalTransform.identity()).isSupported());
        BlueprintState retractedPiston = semantic(
            "minecraft:piston",
            1,
            new ContentId[] { LegacyBlockStateEncoding.EXTENDED, LegacyBlockStateEncoding.FACING },
            new StateValue[] {
                StateValue.booleanValue(false),
                StateValue.direction(StateValue.Direction.UP) });
        assertEquals(2, adapter.resolve(adapter.transform(
            retractedPiston, null, OrthogonalTransform.quarterTurnX()).getState()).getMetadata());

        BlueprintState portal = semantic(
            "minecraft:portal",
            1,
            new ContentId[] { LegacyBlockStateEncoding.AXIS },
            new StateValue[] { StateValue.axis(StateValue.Axis.Z) });
        assertEquals(2, adapter.resolve(adapter.transform(
            portal, null, OrthogonalTransform.quarterTurnY()).getState()).getMetadata());
        assertFalse(adapter.transform(portal, null, OrthogonalTransform.quarterTurnX()).isSupported());

        BlueprintState mushroomCorner = semantic(
            "minecraft:brown_mushroom_block",
            1,
            new ContentId[] { LegacyBlockStateEncoding.SKIN_FACES },
            new StateValue[] { StateValue.directionSet(
                1 << StateValue.Direction.UP.getCode()
                    | 1 << StateValue.Direction.NORTH.getCode()
                    | 1 << StateValue.Direction.WEST.getCode()) });
        assertEquals(3, adapter.resolve(adapter.transform(
            mushroomCorner, null, OrthogonalTransform.mirrorX()).getState()).getMetadata());
        assertFalse(adapter.transform(
            mushroomCorner, null, OrthogonalTransform.quarterTurnX()).isSupported());
    }

    @Test
    public void floorSkullYawAndNbtRotationTransformTogether() throws Exception {
        BlueprintState skull = semantic(
            "minecraft:skull",
            1,
            new ContentId[] { LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW },
            new StateValue[] {
                StateValue.direction(StateValue.Direction.UP),
                StateValue.discreteYaw(16L, 0L) });
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Skull");
        nbt.setByte("SkullType", (byte) 0);
        nbt.setByte("Rot", (byte) 0);

        LegacyBlockStateAdapter.TransformResult result = adapter.transform(
            skull,
            encodeTileEntity(nbt),
            OrthogonalTransform.quarterTurnY());
        assertEquals(1, adapter.resolve(result.getState()).getMetadata());
        NBTTagCompound transformed = decodeTileEntity(result.getTileEntityData());
        assertEquals(4, transformed.getByte("Rot") & 255);
    }

    private static BlueprintState semantic(
        String id,
        int metadata,
        ContentId[] keys,
        StateValue[] values) {
        return LegacyBlockStateEncoding.semantic(ContentId.parse(id), metadata, keys, values);
    }

    private static TileEntityData encodeTileEntity(NBTTagCompound nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return new TileEntityData(bytes.toByteArray());
    }

    private static NBTTagCompound decodeTileEntity(TileEntityData data) throws Exception {
        return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(data.getPayload())));
    }
}
