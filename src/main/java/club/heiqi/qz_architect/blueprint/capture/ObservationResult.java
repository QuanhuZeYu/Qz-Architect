package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

/**
 * 一次活世界观察的有限不可变观察数据（位置＋封闭内容）及其资源租约。
 * 值本身不含活对象——worker 消费的是封闭后的不可变内容；观察完成并封闭不可变输入后，
 * worker 不再持有世界租约（§6.6）。租约是本次观察持有的世界读取租约（可为 null＝本步无需持有），
 * 消费者用完必须 {@link #close()}（幂等）。
 */
public final class ObservationResult implements AutoCloseable {

    private final long x;
    private final long y;
    private final long z;
    private final BlueprintContent content;
    private final AutoCloseable lease;
    private boolean closed;

    public ObservationResult(long x, long y, long z, BlueprintContent content, AutoCloseable lease) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.content = Objects.requireNonNull(content, "content");
        this.lease = lease;
    }

    public long x() { return x; }
    public long y() { return y; }
    public long z() { return z; }
    public BlueprintContent content() { return content; }

    /** 本次观察携带的来源快照，包含环境、适配器契约和捕获代。 */
    public SourceManifest source() { return content.source(); }

    public long observationGeneration() { return source().captureGeneration(); }

    /** 归还本次观察持有的世界读取租约；幂等，未持租约时为空操作。 */
    @Override public void close() throws Exception {
        if (closed || lease == null) return;
        closed = true;
        lease.close();
    }
}
