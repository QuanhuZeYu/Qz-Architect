package club.heiqi.qz_architect.core.model;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static club.heiqi.qz_architect.core.model.ModelOp.Kind.*;

/** 端口同时约束连线、默认值和参数面板；节点的输出类型不依赖宿主控件。 */
public enum ModelOp {
    PATH(Kind.PATH, ModelSite.Input.PATH, bool("closed", false), number("curve", 0)),
    LINE(Kind.PATH, number("x", 12), number("y", 0), number("z", 0)),
    SMOOTH(Kind.PATH, input("path", Kind.PATH), number("steps", 4)),
    BLUEPRINT(GEOMETRY),
    REGION(GEOMETRY, ModelSite.Input.CORNER, number("height", 1), material("material", 0)),
    BOX(GEOMETRY, number("width", 9), number("height", 1), number("depth", 7), material("material", 0)),
    SPHERE(GEOMETRY, number("radius", 3), material("material", 0)),
    CYLINDER(GEOMETRY, number("radius", 3), number("height", 5), number("shell", 0), material("material", 0)),
    FLOOR(GEOMETRY, number("width", 9), number("depth", 7), number("thickness", 1), number("pattern", 0),
        number("scale", 1), material("material", 0), material("trim", 1)),
    ROAD(GEOMETRY, input("path", Kind.PATH), number("width", 5), number("thickness", 1), number("border", 1),
        material("material", 0), material("trim", 1)),
    SAMPLE(POINTS, input("path", Kind.PATH), number("spacing", 4), number("side", 3), number("period", 1)),
    GRID(POINTS, number("columns", 3), number("rows", 2), number("step_x", 5), number("step_z", 5)),
    RING(POINTS, number("radius", 8), number("count", 12)),
    SCATTER(POINTS, number("width", 25), number("depth", 25), number("count", 10), number("seed", 0)),
    OFFSET_POINTS(POINTS, input("points", POINTS), number("x", 0), number("y", 0), number("z", 0)),
    FILTER_POINTS(POINTS, input("points", POINTS), bool("selection", true)),
    INSTANCE(GEOMETRY, input("points", POINTS), geometry(), bool("selection", true), number("turns", 0),
        bool("follow", false)),
    TRANSFORM(GEOMETRY, geometry(), number("x", 0), number("y", 0), number("z", 0), number("turns", 0),
        bool("mirror", false)),
    PLACE(GEOMETRY, geometry(), number("anchor", 0), number("rise", 0)),
    JOIN(GEOMETRY, input("a", GEOMETRY), input("b", GEOMETRY)),
    INTERSECT(GEOMETRY, input("a", GEOMETRY), input("b", GEOMETRY)),
    SUBTRACT(GEOMETRY, input("a", GEOMETRY), input("b", GEOMETRY)),
    PAINT(GEOMETRY, geometry(), bool("selection", true), material("material", 1)),
    FILTER(GEOMETRY, geometry(), bool("selection", true)),
    MATCH(GEOMETRY, geometry(), material("from", 0)),
    REPLACE(GEOMETRY, geometry(), material("from", 0), material("material", 1)),
    SHELL(GEOMETRY, geometry()),
    SCALE(GEOMETRY, geometry(), number("x", 2), number("y", 2), number("z", 2)),
    MATERIAL(Kind.MATERIAL, number("slot", 0)),
    MATERIAL_PARAMETER(Kind.MATERIAL),
    INTEGER_PARAMETER(NUMBER, number("value", 1)),
    BOOLEAN_PARAMETER(BOOLEAN, bool("value", true)),
    BLOCK_VALUE(Kind.MATERIAL),
    MATERIAL_READ(Kind.MATERIAL, input("variable", Kind.MATERIAL)),
    INTEGER_READ(NUMBER, input("variable", NUMBER)),
    BOOLEAN_READ(BOOLEAN, input("variable", BOOLEAN)),
    SWITCH_MATERIAL(Kind.MATERIAL, bool("selection", true), material("yes", 1), material("no", 0)),
    VALUE(NUMBER, number("value", 1)),
    X(NUMBER),
    Y(NUMBER),
    Z(NUMBER),
    INDEX(NUMBER),
    SURFACE(NUMBER, ModelSite.Input.SURFACE),
    DISTANCE(NUMBER, number("x", 0), number("y", 0), number("z", 0)),
    NOISE(NUMBER, number("scale", 4), number("seed", 0)),
    ADD(NUMBER, a(), b(1)),
    SUBTRACT_VALUE(NUMBER, a(), b(1)),
    MULTIPLY(NUMBER, a(), b(2)),
    DIVIDE(NUMBER, a(), b(2)),
    MODULO(NUMBER, a(), b(2)),
    MIN(NUMBER, a(), b(1)),
    MAX(NUMBER, a(), b(1)),
    FLOOR_VALUE(NUMBER, number("value", 0)),
    ABS(NUMBER, number("value", 0)),
    SIN(NUMBER, number("value", 0)),
    COS(NUMBER, number("value", 0)),
    EQUAL(BOOLEAN, a(), b(0)),
    LESS(BOOLEAN, a(), b(1)),
    GREATER(BOOLEAN, a(), b(0)),
    AND(BOOLEAN, bool("a", true), bool("b", true)),
    OR(BOOLEAN, bool("a", false), bool("b", false)),
    NOT(BOOLEAN, bool("value", false)),
    SWITCH(NUMBER, bool("selection", true), number("yes", 1), number("no", 0)),
    GROUP(GEOMETRY),
    OUTPUT(GEOMETRY, geometry()),
    SITE_WIDTH(NUMBER, ModelSite.Input.CORNER),
    SITE_DEPTH(NUMBER, ModelSite.Input.CORNER),
    SITE_DX(NUMBER, ModelSite.Input.CORNER),
    SITE_DZ(NUMBER, ModelSite.Input.CORNER),
    SITE_LENGTH(NUMBER, ModelSite.Input.AXIS),
    SITE_RADIUS(NUMBER, ModelSite.Input.RADIUS),
    SITE_TURNS(NUMBER, ModelSite.Input.AXIS),
    SITE_AXIS(Kind.PATH, ModelSite.Input.AXIS),
    SITE_POINTS(POINTS, ModelSite.Input.POINTS),
    DRAPE(GEOMETRY, ModelSite.Input.SURFACE, geometry());

    public enum Kind {
        GEOMETRY, PATH, POINTS, NUMBER, BOOLEAN, MATERIAL;

        public boolean scalar() {
            return this == NUMBER || this == BOOLEAN || this == MATERIAL;
        }
    }

    public static final class Socket {
        public final String key, initial;
        public final Kind kind;

        Socket(String key, Kind kind, String initial) {
            this.key = key;
            this.kind = kind;
            this.initial = initial;
        }
    }

    public final Kind kind;
    public final List<Socket> sockets;
    final ModelSite.Input site;

    ModelOp(Kind kind, Socket... sockets) {
        this(kind, null, sockets);
    }

    ModelOp(Kind kind, ModelSite.Input site, Socket... sockets) {
        this.site = site;
        this.kind = kind;
        this.sockets = Collections.unmodifiableList(Arrays.asList(sockets));
    }

    public boolean variable() {
        return this == MATERIAL_PARAMETER || this == INTEGER_PARAMETER || this == BOOLEAN_PARAMETER;
    }

    public boolean storesBlock() {
        return this == MATERIAL_PARAMETER || this == BLOCK_VALUE;
    }

    public boolean readsVariable() {
        return this == MATERIAL_READ || this == INTEGER_READ || this == BOOLEAN_READ;
    }

    public ModelOp reader() {
        switch (this) {
            case MATERIAL_PARAMETER:
                return MATERIAL_READ;
            case INTEGER_PARAMETER:
                return INTEGER_READ;
            case BOOLEAN_PARAMETER:
                return BOOLEAN_READ;
            default:
                throw new IllegalArgumentException("该节点不是变量");
        }
    }

    private static Socket input(String key, Kind kind) {
        return new Socket(key, kind, null);
    }

    private static Socket geometry() {
        return input("geometry", GEOMETRY);
    }

    private static Socket number(String key, int value) {
        return new Socket(key, NUMBER, Integer.toString(value));
    }

    private static Socket a() {
        return number("a", 0);
    }

    private static Socket b(int value) {
        return number("b", value);
    }

    private static Socket material(String key, int slot) {
        return new Socket(key, Kind.MATERIAL, Integer.toString(slot));
    }

    private static Socket bool(String key, boolean value) {
        return new Socket(key, BOOLEAN, value ? "1" : "0");
    }
}
