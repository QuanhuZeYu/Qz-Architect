package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;

/** A structural, canonical, policy, or premature-EOF failure in blueprint data. */
public final class BlueprintFormatException extends IOException {

    private static final long serialVersionUID = 1L;

    public BlueprintFormatException(String message) {
        super(message);
    }

    public BlueprintFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
