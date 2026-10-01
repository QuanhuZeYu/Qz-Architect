package club.heiqi.qz_architect.blueprint.capture;

import club.heiqi.qz_architect.blueprint.model.SourceManifest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 同一捕获代的一组位置观察；查询未收录位置返回显式 UNOBSERVED。 */
public final class CaptureObservation {
    private final Map<Long, CaptureCell> cells;
    private final CaptureCompleteness completeness;
    private final SourceManifest source;

    private CaptureObservation(List<CaptureCell> values, CaptureCompleteness completeness, SourceManifest source) {
        this.completeness = Objects.requireNonNull(completeness, "completeness");
        this.source = Objects.requireNonNull(source, "source");
        LinkedHashMap<Long, CaptureCell> copy = new LinkedHashMap<Long, CaptureCell>();
        for (CaptureCell cell : Objects.requireNonNull(values, "cells")) {
            Objects.requireNonNull(cell, "cell");
            if (copy.put(Long.valueOf(cell.localIndex()), cell) != null) {
                throw new IllegalArgumentException("Duplicate capture local index: " + cell.localIndex());
            }
        }
        if (copy.size() != completeness.total()) {
            throw new IllegalArgumentException("Cell count does not match completeness total");
        }
        this.cells = Collections.unmodifiableMap(copy);
        for (CaptureCell cell : this.cells.values()) {
            if (hasSource(cell)) {
                SourceManifest cellSource = cell.source();
                if (!this.source.equals(cellSource)) {
                    throw new IllegalArgumentException("Capture cells must share one source generation");
                }
            }
        }
    }

    public static CaptureObservation of(List<CaptureCell> cells, CaptureCompleteness completeness) {
        List<CaptureCell> copy = new ArrayList<CaptureCell>(Objects.requireNonNull(cells, "cells"));
        return new CaptureObservation(copy, completeness, deriveSource(copy));
    }

    public static CaptureObservation of(List<CaptureCell> cells, CaptureCompleteness completeness,
        SourceManifest source) {
        return new CaptureObservation(new ArrayList<CaptureCell>(Objects.requireNonNull(cells, "cells")),
            completeness, source);
    }

    public CaptureCell cell(long localIndex) {
        if (localIndex < 0L) throw new IllegalArgumentException("localIndex must not be negative");
        CaptureCell cell = cells.get(Long.valueOf(localIndex));
        return cell == null ? CaptureCell.unobserved(localIndex, "position was not observed") : cell;
    }
    public List<CaptureCell> cells() { return Collections.unmodifiableList(new ArrayList<CaptureCell>(cells.values())); }
    public CaptureCompleteness completeness() { return completeness; }
    public SourceManifest source() { return source; }
    public long observationGeneration() { return source.captureGeneration(); }
    public List<CaptureCell> getCells() { return cells(); }
    public CaptureCompleteness getCompleteness() { return completeness; }
    public SourceManifest getSource() { return source; }
    public long getObservationGeneration() { return observationGeneration(); }

    private static boolean hasSource(CaptureCell cell) {
        return cell.kind() == CaptureCell.Kind.OBSERVED
            || cell.kind() == CaptureCell.Kind.IGNORED && cell.reason().originalContent() != null;
    }

    private static SourceManifest deriveSource(List<CaptureCell> cells) {
        for (CaptureCell cell : cells) {
            if (hasSource(cell)) return cell.source();
        }
        return SourceManifest.unknown();
    }
}
