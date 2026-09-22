package club.heiqi.qz_architect.blueprint.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;

public class BlueprintModelTest {

    @Test
    public void contentIdIsStrictCaseSensitiveAsciiAndCanonical() {
        ContentId upper = ContentId.parse("A.ns:Path/One");
        ContentId lower = new ContentId("a.ns", "Path/One");

        assertEquals("A.ns", upper.getNamespace());
        assertEquals("Path/One", upper.getPath());
        assertEquals("A.ns:Path/One", upper.toString());
        assertTrue(upper.compareTo(lower) < 0);
        assertNotEquals(upper, lower);
        assertEquals(upper, ContentId.parse(upper.toString()));
        assertEquals(upper.hashCode(), ContentId.parse(upper.toString()).hashCode());

        assertThrows(IllegalArgumentException.class, () -> ContentId.parse("missing_separator"));
        assertThrows(IllegalArgumentException.class, () -> ContentId.parse(":path"));
        assertThrows(IllegalArgumentException.class, () -> ContentId.parse("namespace:"));
        assertThrows(IllegalArgumentException.class, () -> ContentId.parse("a:b:c"));
        assertThrows(IllegalArgumentException.class, () -> ContentId.parse("a:space here"));
        assertThrows(IllegalArgumentException.class, () -> ContentId.parse("nonascii:\u4E2D"));
    }

    @Test
    public void directionsAxesAndYawHaveFrozenSemantics() {
        StateValue.Direction[] directions = {
            StateValue.Direction.DOWN,
            StateValue.Direction.UP,
            StateValue.Direction.NORTH,
            StateValue.Direction.SOUTH,
            StateValue.Direction.WEST,
            StateValue.Direction.EAST };
        for (int code = 0; code < directions.length; code++) {
            assertEquals(code, directions[code].getCode());
            assertSame(directions[code], StateValue.Direction.fromCode(code));
        }
        assertThrows(IllegalArgumentException.class, () -> StateValue.Direction.fromCode(6));
        assertEquals(0, StateValue.Axis.X.getCode());
        assertEquals(1, StateValue.Axis.Y.getCode());
        assertEquals(2, StateValue.Axis.Z.getCode());
        assertThrows(IllegalArgumentException.class, () -> StateValue.Axis.fromCode(3));

        StateValue set = StateValue.directionSet(1 << StateValue.Direction.DOWN.getCode()
            | 1 << StateValue.Direction.EAST.getCode());
        assertTrue(set.containsDirection(StateValue.Direction.DOWN));
        assertTrue(set.containsDirection(StateValue.Direction.EAST));
        assertFalse(set.containsDirection(StateValue.Direction.UP));
        assertThrows(IllegalArgumentException.class, () -> StateValue.directionSet(0x40));

        StateValue yaw = StateValue.discreteYaw(16, 15);
        assertEquals(16, yaw.getDiscreteYawStepCount());
        assertEquals(15, yaw.getDiscreteYawIndex());
        assertThrows(IllegalArgumentException.class, () -> StateValue.discreteYaw(0, 0));
        assertThrows(IllegalArgumentException.class, () -> StateValue.discreteYaw(6, 0));
        assertThrows(IllegalArgumentException.class, () -> StateValue.discreteYaw(4, 4));
    }

    @Test
    public void stateValuesAreStrictImmutableValues() {
        StateValue direction = StateValue.direction(StateValue.Direction.NORTH);
        assertEquals(direction, StateValue.direction(StateValue.Direction.NORTH));
        assertEquals(direction.hashCode(), StateValue.direction(StateValue.Direction.NORTH).hashCode());
        assertNotEquals(direction, StateValue.axis(StateValue.Axis.Z));
        assertEquals(-1, StateValue.integer(-1).getInteger());
        assertTrue(StateValue.booleanValue(true).getBoolean());
        assertEquals("\uFEFF token ", StateValue.token("\uFEFF token ").getToken());
        assertThrows(IllegalArgumentException.class, () -> StateValue.token(""));
        assertThrows(IllegalArgumentException.class, () -> StateValue.token("\uD800"));
        assertThrows(IllegalStateException.class, direction::getInteger);
    }

    @Test
    public void blueprintStateRequiresCanonicalPropertiesAndDefendsArrays() {
        ContentId type = ContentId.parse("test:block");
        ContentId first = ContentId.parse("test:a");
        ContentId second = ContentId.parse("test:b");
        ContentId[] keys = { first, second };
        StateValue[] values = { StateValue.booleanValue(true), StateValue.integer(7) };
        BlueprintState state = BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, type, keys, values);
        BlueprintState equal = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"),
            new ContentId[] { ContentId.parse("test:a"), ContentId.parse("test:b") },
            new StateValue[] { StateValue.booleanValue(true), StateValue.integer(7) });

        keys[0] = ContentId.parse("test:z");
        values[0] = StateValue.booleanValue(false);
        assertEquals(first, state.getPropertyKey(0));
        assertTrue(state.getPropertyValue(0).getBoolean());
        ContentId[] leakedKeys = state.getPropertyKeys();
        StateValue[] leakedValues = state.getPropertyValues();
        leakedKeys[0] = ContentId.parse("test:z");
        leakedValues[0] = StateValue.booleanValue(false);
        assertEquals(first, state.getPropertyKey(0));
        assertTrue(state.getPropertyValue(0).getBoolean());
        assertNotSame(leakedKeys, state.getPropertyKeys());
        assertNotSame(leakedValues, state.getPropertyValues());
        assertEquals(state, equal);
        assertEquals(state.hashCode(), equal.hashCode());
        assertSame(BlueprintState.empty(), BlueprintState.empty());
        assertTrue(BlueprintState.empty().isEmpty());

        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, type, new ContentId[] { second, first }, values));
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, type, new ContentId[] { first, first }, values));
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, type, new ContentId[] { first }, values));
    }

    @Test
    public void paletteVolumeUsesUnsignedByteAndShortBoundaries() {
        PaletteIdVolume.Builder bytes = new PaletteIdVolume.Builder(2, 256);
        bytes.append(0).append(255);
        PaletteIdVolume byteVolume = bytes.freeze();
        assertFalse(byteVolume.usesShortBacking());
        assertEquals(0, byteVolume.get(0));
        assertEquals(255, byteVolume.get(1));

        PaletteIdVolume.Builder shorts = new PaletteIdVolume.Builder(2, 257);
        shorts.append(0).append(256);
        PaletteIdVolume shortVolume = shorts.freeze();
        assertTrue(shortVolume.usesShortBacking());
        assertEquals(256, shortVolume.get(1));

        PaletteIdVolume max = new PaletteIdVolume.Builder(1, 4097).append(4096).freeze();
        assertTrue(max.usesShortBacking());
        assertEquals(4096, max.get(0));
        assertThrows(IllegalArgumentException.class, () -> new PaletteIdVolume.Builder(1, 4098));
        assertThrows(IllegalArgumentException.class, () -> new PaletteIdVolume.Builder(1, 2).append(2));
    }

    @Test
    public void paletteVolumeBuilderMustFillOnceAndNeverWritesAfterFreeze() {
        PaletteIdVolume.Builder builder = new PaletteIdVolume.Builder(2, 2);
        builder.append(1);
        assertThrows(IllegalStateException.class, builder::freeze);
        builder.append(0);
        PaletteIdVolume volume = builder.freeze();
        assertEquals(2, volume.length());
        assertThrows(IllegalStateException.class, () -> builder.append(0));
        assertThrows(IllegalStateException.class, builder::freeze);
        assertThrows(IndexOutOfBoundsException.class, () -> volume.get(2));
    }

    @Test
    public void cubicCellFreezesDenseCanonicalLocalPalette() {
        BlueprintState first = state("first");
        BlueprintState second = state("second");
        BlueprintState[] palette = { BlueprintState.empty(), first, second };
        CubicCell cell = new CubicCell(palette, volume(3, 0, 1, 0, 2));

        palette[1] = state("mutated");
        BlueprintState[] leaked = cell.getPalette();
        leaked[1] = state("leaked");
        assertSame(first, cell.getPaletteState(1));
        assertSame(second, cell.getPaletteState(2));
        assertEquals(0, cell.getPaletteId(0));
        assertEquals(1, cell.getPaletteId(1));
        assertEquals(2, cell.getPaletteId(3));
        assertEquals(cell, new CubicCell(
            new BlueprintState[] { BlueprintState.empty(), first, second },
            volume(3, 0, 1, 0, 2)));
    }

    @Test
    public void cubicCellRejectsDuplicateUnreferencedAndSkippedPaletteStates() {
        BlueprintState first = state("first");
        BlueprintState second = state("second");
        assertThrows(
            IllegalArgumentException.class,
            () -> new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), first, first },
                volume(3, 1, 2)));
        assertThrows(
            IllegalArgumentException.class,
            () -> new CubicCell(new BlueprintState[] { BlueprintState.empty(), first }, volume(2)));
        assertThrows(
            IllegalArgumentException.class,
            () -> new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), first, second },
                volume(3, 2, 1)));
        assertThrows(
            IllegalArgumentException.class,
            () -> new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), BlueprintState.empty() },
                volume(2, 1)));
        assertThrows(
            IllegalArgumentException.class,
            () -> new CubicCell(
                new BlueprintState[] { BlueprintState.empty() },
                filledVolume(CubicCell.VOLUME - 1, 1, 0)));
    }

    @Test
    public void localAndCellIndexesAreXThenZThenY() {
        assertEquals(0, CubicCell.localIndex(0, 0, 0));
        assertEquals(1, CubicCell.localIndex(1, 0, 0));
        assertEquals(16, CubicCell.localIndex(0, 0, 1));
        assertEquals(256, CubicCell.localIndex(0, 1, 0));
        assertEquals(4095, CubicCell.localIndex(15, 15, 15));

        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:order"), "Order", 17, 33, 18);
        assertEquals(2, header.getCellCountX());
        assertEquals(3, header.getCellCountY());
        assertEquals(2, header.getCellCountZ());
        assertEquals(12, header.getCellCount());
        assertEquals(1, header.getCellX(1));
        assertEquals(1, header.getCellZ(2));
        assertEquals(1, header.getCellY(4));
        assertEquals(0, header.getCellX(4));
        assertEquals(0, header.getCellZ(4));
    }

    @Test
    public void headerRejectsInvalidUnicodeDimensionsAndDerivedOverflow() {
        ContentId id = ContentId.parse("test:header");
        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "", 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "\uDC00", 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "Name", 0, 1, 1));
        assertThrows(
            IllegalArgumentException.class,
            () -> new BlueprintHeader(id, "Huge", Long.MAX_VALUE, Long.MAX_VALUE, 1));
    }

    /**
     * 放置原点的边界语义：默认构造器把原点放在 AABB min（几何零点），全参构造器只接受落在蓝图内部的
     * 锚点；越界原点必须当场拒绝——它会以原点对齐锚点，等于把蓝图放到锚点之外。
     */
    @Test
    public void headerKeepsPlacementOriginInsideTheBlueprint() {
        ContentId id = ContentId.parse("test:origin");
        BlueprintHeader defaulted = new BlueprintHeader(id, "Origin", 5, 6, 7);
        assertEquals(0L, defaulted.getOriginX());
        assertEquals(0L, defaulted.getOriginY());
        assertEquals(0L, defaulted.getOriginZ());

        BlueprintHeader anchored = new BlueprintHeader(id, "Origin", 5, 6, 7, 4L, 5L, 6L);
        assertEquals(4L, anchored.getOriginX());
        assertEquals(5L, anchored.getOriginY());
        assertEquals(6L, anchored.getOriginZ());
        assertNotEquals("原点不同的两份 header 不相等", defaulted, anchored);

        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "Origin", 5, 6, 7, 5L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "Origin", 5, 6, 7, 0L, 6L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new BlueprintHeader(id, "Origin", 5, 6, 7, 0L, 0L, -1L));
    }

    @Test
    public void blueprintEnforcesBoundaryPaddingAndValueEquality() {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:padding"), "Padding", 17, 16, 16);
        CubicCell empty = emptyCell();
        CubicCell validBoundary = cellWithContentAt(CubicCell.localIndex(0, 0, 0), "boundary");
        Blueprint first = Blueprint.builder(header).append(empty).append(validBoundary).build();
        Blueprint second = Blueprint.builder(header).append(empty).append(validBoundary).build();

        assertEquals(2, first.getCellCount());
        assertSame(validBoundary, first.getCell(1L));
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());

        CubicCell outside = cellWithContentAt(CubicCell.localIndex(1, 0, 0), "outside");
        Blueprint.Builder invalid = Blueprint.builder(header).append(empty);
        assertThrows(IllegalArgumentException.class, () -> invalid.append(outside));
    }

    @Test
    public void blueprintUsesMultiplePagesAndBuilderFreezes() {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:paged"), "Paged", 257L * 16, 16, 16);
        CubicCell empty = emptyCell();
        Blueprint.Builder builder = Blueprint.builder(header);
        for (int index = 0; index < 257; index++) {
            builder.append(empty);
        }
        Blueprint blueprint = builder.build();

        assertEquals(257, blueprint.getCellCount());
        assertSame(empty, blueprint.getCell(0));
        assertSame(empty, blueprint.getCell(256L));
        assertThrows(IllegalStateException.class, () -> builder.append(empty));
        assertThrows(IllegalStateException.class, builder::build);
        assertThrows(IndexOutOfBoundsException.class, () -> blueprint.getCell(257));
    }

    private static BlueprintState state(String path) {
        return BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:" + path),
            new ContentId[0],
            new StateValue[0]);
    }

    private static PaletteIdVolume volume(int paletteCount, int... leadingIds) {
        PaletteIdVolume.Builder builder = new PaletteIdVolume.Builder(CubicCell.VOLUME, paletteCount);
        for (int id : leadingIds) {
            builder.append(id);
        }
        while (builder.size() < CubicCell.VOLUME) {
            builder.append(0);
        }
        return builder.freeze();
    }

    private static PaletteIdVolume filledVolume(int length, int paletteCount, int id) {
        PaletteIdVolume.Builder builder = new PaletteIdVolume.Builder(length, paletteCount);
        while (builder.size() < length) {
            builder.append(id);
        }
        return builder.freeze();
    }

    private static CubicCell emptyCell() {
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, volume(1));
    }

    private static CubicCell cellWithContentAt(int contentIndex, String path) {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == contentIndex ? 1 : 0);
        }
        return new CubicCell(
            new BlueprintState[] { BlueprintState.empty(), state(path) },
            ids.freeze());
    }
}
