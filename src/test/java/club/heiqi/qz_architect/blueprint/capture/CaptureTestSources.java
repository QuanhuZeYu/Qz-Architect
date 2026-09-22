package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/** 现有纯cell回归的输入夹具；生产只接完整内容源。 */
public final class CaptureTestSources {
    @FunctionalInterface public interface States { BlueprintState read(long x, long y, long z) throws IOException; }
    @FunctionalInterface public interface Components { ComponentData[] read(long x, long y, long z) throws IOException; }
    public static DenseBlueprintCellSource cells(BlueprintHeader header, States states) {
        return cells(header, states, (x,y,z) -> new ComponentData[0]);
    }
    public static DenseBlueprintCellSource cells(BlueprintHeader header, States states, Components components) {
        return cells(header, states, components, BlueprintDecodePolicy.defaultPolicy());
    }
    public static DenseBlueprintCellSource cells(BlueprintHeader header, States states, Components components, BlueprintDecodePolicy policy) {
        return new DenseBlueprintCellSource(header, (x,y,z) -> {
            BlueprintState state = states.read(x,y,z);
            return new BlueprintContent(state, state.isEmpty() ? new ComponentData[0] : components.read(x,y,z));
        }, policy);
    }
    private CaptureTestSources() {}
}
