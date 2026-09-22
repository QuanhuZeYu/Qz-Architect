package club.heiqi.qz_architect.blueprint.placement;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.model.Blueprint;

/** Shared resource limits and strict framing required by every placement QZBP consumer. */
public final class PlacementBlueprints {

    private PlacementBlueprints() {}

    public static Blueprint decode(byte[] qzbp) throws IOException {
        return decode(qzbp, decodePolicy());
    }

    /** 服务器入口使用：传入由服务器配置构建的收紧 policy（多人服务器安全设计 N3）。 */
    public static Blueprint decode(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(qzbp, "qzbp");
        Objects.requireNonNull(policy, "policy");
        if (qzbp.length == 0) {
            throw new BlueprintFormatException("Placement QZBP is empty");
        }
        ByteArrayInputStream input = new ByteArrayInputStream(qzbp);
        Blueprint blueprint = QzbpCodec.read(input, policy);
        if (input.read() != -1) {
            throw new BlueprintFormatException("Placement QZBP has trailing bytes");
        }
        new BlueprintStateCursor(blueprint);
        return blueprint;
    }

    /** BUILD 专用入口：头部先校验，调用方按共享预算推进完整性屏障后才消费 cell。 */
    public static IndexedBlueprint openBuild(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        IndexedBlueprint source = new IndexedBlueprint(qzbp, policy);
        try {
            new BlueprintStateCursor(source);
            return source;
        } catch (RuntimeException | LinkageError failure) {
            try {
                source.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** 严格默认限额（十项保守硬上限），替代 permissive；服务器可用配置覆盖放宽。 */
    public static BlueprintDecodePolicy decodePolicy() {
        return BlueprintDecodePolicy.defaultPolicy();
    }
}
