package club.heiqi.qz_architect.blueprint.placement;

/** Policy for states that cannot be represented after a placement transform. */
public enum PlacementMode {
    STRICT(0),
    SKIP_UNPLACEABLE(1);

    private final int code;

    PlacementMode(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static PlacementMode fromCode(int code) {
        for (PlacementMode mode : values()) {
            if (mode.code == code) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown placement mode: " + code);
    }
}
