package club.heiqi.qz_architect.blueprint.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A <b>fully materialized</b> blueprint with paged cells and long-indexed random access.
 *
 * <p>它实现 {@link CellSource}，因此放置 / 预览的消费方可以只依赖那个接口；本类保留给
 * "确实需要整份在内存"的场景（小蓝图、测试、需要遍历全部 cell 的比对）。大蓝图请用
 * {@code blueprint.io.LazyBlueprint}——它按需解码、内存有界。</p>
 */
public final class Blueprint implements CellSource {

    private static final int CELL_PAGE_SIZE = 256;

    private final BlueprintHeader header;
    private final Map<Long, CubicCell[]> pages;
    private final SourceManifest source;

    private Blueprint(BlueprintHeader header, Map<Long, CubicCell[]> pages, SourceManifest source) {
        this.source = Objects.requireNonNull(source, "source");
        this.header = header.withSource(this.source);
        this.pages = Collections.unmodifiableMap(pages);
    }

    public static Builder builder(BlueprintHeader header) {
        return new Builder(header);
    }

    @Override
    public BlueprintHeader getHeader() {
        return header;
    }

    /** 捕获来源快照；蓝图消费方只能读取，不能反向修改它。 */
    public SourceManifest getSource() {
        return source;
    }

    @Override
    public long getCellCount() {
        return header.getCellCount();
    }

    @Override
    public CubicCell getCell(long cellIndex) {
        if (cellIndex < 0 || cellIndex >= header.getCellCount()) {
            throw new IndexOutOfBoundsException("Cell index: " + cellIndex);
        }
        CubicCell[] page = pages.get(Long.valueOf(cellIndex / CELL_PAGE_SIZE));
        if (page == null) {
            throw new IllegalStateException("Materialized blueprint page is missing");
        }
        return page[(int) (cellIndex % CELL_PAGE_SIZE)];
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Blueprint)) {
            return false;
        }
        Blueprint that = (Blueprint) other;
        if (!header.equals(that.header) || !source.equals(that.source)) {
            return false;
        }
        for (long index = 0; index < header.getCellCount(); index++) {
            if (!getCell(index).equals(that.getCell(index))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 31 * header.hashCode() + source.hashCode();
        for (long index = 0; index < header.getCellCount(); index++) {
            result = 31 * result + getCell(index).hashCode();
        }
        return result;
    }

    public static final class Builder {

        private final BlueprintHeader header;
        private final Map<Long, CubicCell[]> pages = new HashMap<Long, CubicCell[]>();
        private SourceManifest source;
        private long size;
        private boolean built;

        public Builder(BlueprintHeader header) {
            this.header = Objects.requireNonNull(header, "header");
            this.source = header.getSource();
        }

        public Builder source(SourceManifest source) {
            requireMutable();
            this.source = Objects.requireNonNull(source, "source");
            return this;
        }

        public SourceManifest source() {
            return source;
        }

        public Builder append(CubicCell cell) {
            requireMutable();
            if (size == header.getCellCount()) {
                throw new IllegalStateException("Blueprint already contains every derived cell");
            }
            Objects.requireNonNull(cell, "cell");
            validatePadding(header, size, cell);

            long pageIndex = size / CELL_PAGE_SIZE;
            int pageOffset = (int) (size % CELL_PAGE_SIZE);
            CubicCell[] page = pages.get(Long.valueOf(pageIndex));
            if (page == null) {
                long remaining = header.getCellCount() - size;
                page = new CubicCell[(int) Math.min(CELL_PAGE_SIZE, remaining)];
                pages.put(Long.valueOf(pageIndex), page);
            }
            page[pageOffset] = cell;
            size++;
            return this;
        }

        public Blueprint build() {
            requireMutable();
            if (size != header.getCellCount()) {
                throw new IllegalStateException("Blueprint must contain every derived cell before build");
            }
            built = true;
            return new Blueprint(header, pages, source);
        }

        public long size() {
            return size;
        }

        private void requireMutable() {
            if (built) {
                throw new IllegalStateException("Blueprint builder has already built its value");
            }
        }
    }

    private static void validatePadding(BlueprintHeader header, long cellIndex, CubicCell cell) {
        int validX = validLocalSize(header.getSizeX(), header.getCellX(cellIndex));
        int validY = validLocalSize(header.getSizeY(), header.getCellY(cellIndex));
        int validZ = validLocalSize(header.getSizeZ(), header.getCellZ(cellIndex));
        if (validX == CubicCell.EDGE && validY == CubicCell.EDGE && validZ == CubicCell.EDGE) {
            return;
        }
        for (int y = 0; y < CubicCell.EDGE; y++) {
            for (int z = 0; z < CubicCell.EDGE; z++) {
                for (int x = 0; x < CubicCell.EDGE; x++) {
                    if ((x >= validX || y >= validY || z >= validZ) && cell.getPaletteId(x, y, z) != 0) {
                        throw new IllegalArgumentException("Cell has non-empty padding outside the blueprint AABB");
                    }
                }
            }
        }
    }

    private static int validLocalSize(long dimension, long cellCoordinate) {
        long cellStart = cellCoordinate * CubicCell.EDGE;
        return (int) Math.min(CubicCell.EDGE, dimension - cellStart);
    }
}
