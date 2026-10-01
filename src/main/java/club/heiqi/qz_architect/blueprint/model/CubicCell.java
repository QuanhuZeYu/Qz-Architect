package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;

/** A self-contained 16-cubed dense cell with a canonical local palette. */
public final class CubicCell {

    public static final int EDGE = 16;
    public static final int VOLUME = EDGE * EDGE * EDGE;

    private final BlueprintState[] palette;
    private final PaletteIdVolume paletteIds;
    private final int[] componentIndices;
    private final ComponentData[][] components;
    private final CaptureCell[] captureCells;
    private final int hashCode;

    public CubicCell(BlueprintState[] palette, PaletteIdVolume paletteIds) {
        this(palette, paletteIds, new int[0], new ComponentData[0][]);
    }

    public CubicCell(
        BlueprintState[] palette,
        PaletteIdVolume paletteIds,
        int[] componentIndices,
        ComponentData[][] components) {
        this(palette, paletteIds, componentIndices, components, new CaptureCell[0]);
    }

    /**
     * Constructs a cell while retaining sparse capture states that cannot be represented
     * by the executable palette. An absent entry means the cell content is observed by
     * the ordinary palette/component representation; it never means an unobserved cell.
     */
    public CubicCell(
        BlueprintState[] palette,
        PaletteIdVolume paletteIds,
        int[] componentIndices,
        ComponentData[][] components,
        CaptureCell[] captureCells) {
        Objects.requireNonNull(palette, "palette");
        this.paletteIds = Objects.requireNonNull(paletteIds, "paletteIds");
        Objects.requireNonNull(componentIndices, "componentIndices");
        Objects.requireNonNull(components, "components");
        Objects.requireNonNull(captureCells, "captureCells");
        if (componentIndices.length != components.length) {
            throw new IllegalArgumentException("Component indices and payload counts must match");
        }
        if (palette.length < 1 || palette.length > PaletteIdVolume.MAX_PALETTE_COUNT) {
            throw new IllegalArgumentException("Cell palette count must be between 1 and 4097");
        }
        if (paletteIds.length() != VOLUME) {
            throw new IllegalArgumentException("A CubicCell must contain exactly " + VOLUME + " IDs");
        }
        if (paletteIds.getPaletteCount() != palette.length) {
            throw new IllegalArgumentException("Palette and ID volume palette counts must match");
        }

        this.palette = palette.clone();
        if (this.palette[0] != BlueprintState.empty()) {
            throw new IllegalArgumentException("Cell palette ID 0 must be the EmptyState singleton");
        }

        Set<BlueprintState> uniqueStates = new HashSet<BlueprintState>();
        for (int id = 1; id < this.palette.length; id++) {
            BlueprintState state = Objects.requireNonNull(this.palette[id], "palette state");
            if (state.isEmpty()) {
                throw new IllegalArgumentException("Only palette ID 0 may be EmptyState");
            }
            if (!uniqueStates.add(state)) {
                throw new IllegalArgumentException("Cell palette contains a duplicate content state");
            }
        }

        boolean[] referenced = new boolean[this.palette.length];
        int nextFirstReference = 1;
        for (int localIndex = 0; localIndex < VOLUME; localIndex++) {
            int id = paletteIds.get(localIndex);
            if (id < 0 || id >= this.palette.length) {
                throw new IllegalArgumentException("Palette ID is outside the cell palette at local index " + localIndex);
            }
            if (id != 0 && !referenced[id]) {
                if (id != nextFirstReference) {
                    throw new IllegalArgumentException("Palette IDs must follow first-reference order");
                }
                referenced[id] = true;
                nextFirstReference++;
            }
        }
        if (nextFirstReference != this.palette.length) {
            throw new IllegalArgumentException("Every non-empty palette state must be referenced");
        }

        this.componentIndices = componentIndices.clone();
        this.components = components.clone();
        int previousIndex = -1;
        for (int entry = 0; entry < this.componentIndices.length; entry++) {
            int localIndex = this.componentIndices[entry];
            if (localIndex <= previousIndex || localIndex >= VOLUME) {
                throw new IllegalArgumentException("Component local indices must be strictly increasing within the cell");
            }
            if (paletteIds.get(localIndex) == 0) {
                throw new IllegalArgumentException("EmptyState cannot carry Component data");
            }
            this.components[entry] = BlueprintContent.canonicalComponents(this.components[entry]);
            if (this.components[entry].length == 0) throw new IllegalArgumentException("Sparse component entry must not be empty");
            previousIndex = localIndex;
        }

        this.captureCells = captureCells.clone();
        int previousCaptureIndex = -1;
        for (CaptureCell capture : this.captureCells) {
            Objects.requireNonNull(capture, "capture cell");
            long localIndex = capture.localIndex();
            if (localIndex <= previousCaptureIndex || localIndex >= VOLUME) {
                throw new IllegalArgumentException("Capture local indices must be strictly increasing within the cell");
            }
            if (capture.kind() == CaptureCell.Kind.UNOBSERVED && paletteIds.get((int) localIndex) != 0) {
                throw new IllegalArgumentException("UNOBSERVED capture cells must not carry executable content");
            }
            previousCaptureIndex = (int) localIndex;
        }

        int result = 31 * Arrays.hashCode(this.palette) + paletteIds.hashCode();
        result = 31 * result + Arrays.hashCode(this.componentIndices);
        result = 31 * result + Arrays.deepHashCode(this.components);
        hashCode = 31 * result + Arrays.hashCode(this.captureCells);
    }

    public static int localIndex(int x, int y, int z) {
        if (x < 0 || x >= EDGE || y < 0 || y >= EDGE || z < 0 || z >= EDGE) {
            throw new IndexOutOfBoundsException("Cell coordinates must be between 0 and 15");
        }
        return (y * EDGE + z) * EDGE + x;
    }

    public int getPaletteCount() {
        return palette.length;
    }

    public BlueprintState getPaletteState(int id) {
        return palette[id];
    }

    public BlueprintState[] getPalette() {
        return palette.clone();
    }

    public PaletteIdVolume getPaletteIds() {
        return paletteIds;
    }

    public int getPaletteId(int localIndex) {
        return paletteIds.get(localIndex);
    }

    public int getPaletteId(int x, int y, int z) {
        return getPaletteId(localIndex(x, y, z));
    }

    public BlueprintState getState(int x, int y, int z) {
        return palette[getPaletteId(x, y, z)];
    }

    public int getComponentPositionCount() {
        return componentIndices.length;
    }

    public int getComponentLocalIndex(int entry) {
        return componentIndices[entry];
    }

    public int getComponentCountByEntry(int entry) { return components[entry].length; }

    public ComponentData getComponentByEntry(int entry, int component) { return components[entry][component]; }

    public ComponentData[] getComponentsByEntry(int entry) {
        return components[entry].clone();
    }

    public ComponentData[] getComponents(int localIndex) {
        if (localIndex < 0 || localIndex >= VOLUME) {
            throw new IndexOutOfBoundsException("Cell local index: " + localIndex);
        }
        int entry = Arrays.binarySearch(componentIndices, localIndex);
        return entry < 0 ? new ComponentData[0] : components[entry].clone();
    }

    public int getCapturePositionCount() { return captureCells.length; }

    public CaptureCell getCaptureByEntry(int entry) { return captureCells[entry]; }

    /** Returns the explicit capture record, or null when the ordinary cell data is authoritative. */
    public CaptureCell getCaptureCell(int localIndex) {
        if (localIndex < 0 || localIndex >= VOLUME) {
            throw new IndexOutOfBoundsException("Cell local index: " + localIndex);
        }
        int low = 0;
        int high = captureCells.length - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            long value = captureCells[middle].localIndex();
            if (value < localIndex) low = middle + 1;
            else if (value > localIndex) high = middle - 1;
            else return captureCells[middle];
        }
        return null;
    }

    public CaptureCell[] getCaptureCells() { return captureCells.clone(); }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CubicCell)) {
            return false;
        }
        CubicCell that = (CubicCell) other;
        return Arrays.equals(palette, that.palette)
            && paletteIds.equals(that.paletteIds)
            && Arrays.equals(componentIndices, that.componentIndices)
            && Arrays.deepEquals(components, that.components)
            && Arrays.equals(captureCells, that.captureCells);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }
}
