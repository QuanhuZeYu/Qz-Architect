package club.heiqi.qz_architect.client;

/** 独立操作提示；按键和上下文为正文，阻碍条件另用警告色表达。 */
public final class OperationHintModel {
    public enum Kind { NONE, CAPTURE, BUILD, MOVE }

    private final Kind kind;
    private final String label;
    private final String hint;
    private final String controls;
    private final boolean blocked;

    private OperationHintModel(Builder builder) {
        kind = builder.kind;
        label = clean(builder.label);
        hint = clean(builder.hint);
        controls = clean(builder.controls);
        blocked = builder.blocked && !hint.isEmpty();
    }

    public static Builder builder() { return new Builder(); }

    public static OperationHintModel empty() { return builder().label("").build(); }

    public Kind getKind() { return kind; }
    public String getLabel() { return label; }
    public String getControls() { return controls; }
    public String getHint() { return blocked ? hint : ""; }
    public boolean isBlocked() { return blocked; }
    public boolean isVisible() { return !label.isEmpty(); }

    private static String clean(String value) { return value == null ? "" : value.trim(); }

    public static final class Builder {
        private Kind kind = Kind.NONE;
        private String label = "";
        private String hint = "";
        private String controls = "";
        private boolean blocked;
        public Builder kind(Kind value) { kind = value == null ? Kind.NONE : value; return this; }
        public Builder label(String value) { label = value; return this; }
        public Builder controls(String value) { controls = value; return this; }
        public Builder hint(String value) { hint = value; return this; }
        public Builder blocked(boolean value) { blocked = value; return this; }
        public OperationHintModel build() { return new OperationHintModel(this); }
    }
}
