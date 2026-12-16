package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** 图库变更队列中的分片生成任务。取消只作用于尚未发布的结果。 */
public interface BlueprintJob extends Closeable {
    BlueprintIdentity advance(BlueprintIndex index, long deadline, BooleanSupplier active) throws IOException;

    void cancel();

    boolean cancelled();

    int percent();

    BlueprintIdentity published();

    default BlueprintIdentity revising() {
        return null;
    }

    default boolean unknown() {
        return false;
    }
}
