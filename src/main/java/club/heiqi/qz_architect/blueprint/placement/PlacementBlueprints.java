package club.heiqi.qz_architect.blueprint.placement;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.LazyBlueprint;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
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

    /**
     * 打开一个<b>按需解码</b>的 cell 来源：不物化全部 cell，峰值内存有界。
     *
     * <p>给放置与预览这条顺序访问的路径用（见 {@link LazyBlueprint}）。头部与限额在构造期即校验，
     * 因此"版本不支持 / 头部损坏 / cell 数超限"在受理点就会以 {@link IOException} 报出，
     * 与整份解码的失败时机一致。</p>
     *
     * @param qzbp   完整 QZBP 字节
     * @param policy 解码限额
     * @return 按需解码的来源
     * @throws IOException 头部损坏、版本不支持或 cell 数超限
     */
    public static LazyBlueprint open(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        return new LazyBlueprint(qzbp, policy);
    }

    /** 严格默认限额（九项保守硬上限），替代 permissive；服务器可用配置覆盖放宽。 */
    public static BlueprintDecodePolicy decodePolicy() {
        return BlueprintDecodePolicy.strictDefaults();
    }
}
