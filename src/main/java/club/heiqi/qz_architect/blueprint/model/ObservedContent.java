package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/** 带捕获代的已观察内容，避免执行端把旧观察误认为当前事实。 */
public final class ObservedContent {
    private final long localIndex;
    private final BlueprintContent content;
    private final long observationGeneration;

    public ObservedContent(long localIndex, BlueprintContent content, long observationGeneration) {
        if (localIndex < 0L || observationGeneration < 0L) {
            throw new IllegalArgumentException("localIndex and observationGeneration must not be negative");
        }
        this.localIndex = localIndex;
        this.content = Objects.requireNonNull(content, "content");
        this.observationGeneration = observationGeneration;
    }
    public long localIndex() { return localIndex; }
    public BlueprintContent content() { return content; }
    public long observationGeneration() { return observationGeneration; }
    public long getLocalIndex() { return localIndex; }
    public BlueprintContent getContent() { return content; }
    public long getObservationGeneration() { return observationGeneration; }
}
