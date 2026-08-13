package club.heiqi.qz_architect.blueprint.placement;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;

/** Shared resource limits and strict framing required by every placement QZBP consumer. */
public final class PlacementBlueprints {

    private PlacementBlueprints() {}

    public static Blueprint decode(byte[] qzbp) throws IOException {
        Objects.requireNonNull(qzbp, "qzbp");
        if (qzbp.length == 0) {
            throw new BlueprintFormatException("Placement QZBP is empty");
        }
        ByteArrayInputStream input = new ByteArrayInputStream(qzbp);
        Blueprint blueprint = QzbpCodec.read(input, decodePolicy());
        if (input.read() != -1) {
            throw new BlueprintFormatException("Placement QZBP has trailing bytes");
        }
        new BlueprintStateCursor(blueprint);
        return blueprint;
    }

    public static BlueprintDecodePolicy decodePolicy() {
        return BlueprintDecodePolicy.permissive();
    }
}
