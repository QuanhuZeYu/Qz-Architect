package club.heiqi.qz_architect.integration.minecraft.vanilla;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 铁轨的连接面集合和坡顶方向共同决定形态；供电轨的 bit 8 不属于弯道编号。 */
public final class RailFamily extends MetadataStateFamily {
    private static final Direction[] SLOPE = { null, null, Direction.EAST, Direction.WEST, Direction.NORTH, Direction.SOUTH,
        null, null, null, null };
    private static final int NS = bit(Direction.NORTH) | bit(Direction.SOUTH);
    private static final int EW = bit(Direction.EAST) | bit(Direction.WEST);
    private static final int[] CONNECTIONS = { NS, EW, EW, EW, NS, NS,
        bit(Direction.SOUTH) | bit(Direction.EAST), bit(Direction.SOUTH) | bit(Direction.WEST),
        bit(Direction.NORTH) | bit(Direction.WEST), bit(Direction.NORTH) | bit(Direction.EAST) };
    public static VanillaStateRule ruleFor(ContentId id) {
        switch (id.getPath()) {
            case "rail": case "golden_rail": case "detector_rail": case "activator_rail": return new RailFamily();
            default: return null;
        }
    }
    private static final String[] SHAPES = { "straight_ns", "straight_ew", "ascending_east", "ascending_west",
        "ascending_north", "ascending_south", "curve_se", "curve_sw", "curve_nw", "curve_ne" };

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<club.heiqi.qz_architect.blueprint.model.BlueprintState> captureState(ContentId id, int metadata) {
        String name = id.getPath();
        if (!(name.equals("rail") || name.equals("golden_rail") || name.equals("detector_rail") || name.equals("activator_rail"))) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("未知轨道内容: " + id);
        }
        int shape = name.equals("rail") ? metadata : metadata & 7;
        int limit = name.equals("rail") ? CONNECTIONS.length : 6;
        if (shape < 0 || shape >= limit) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("轨道形状含未解释位: " + metadata);
        if (name.equals("rail")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "shape" }, new club.heiqi.qz_architect.blueprint.model.StateValue[] { StateValue.token(SHAPES[shape]) }));
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
            new String[] { "powered", "shape" }, new club.heiqi.qz_architect.blueprint.model.StateValue[] {
                StateValue.booleanValue((metadata & 8) != 0), StateValue.token(SHAPES[shape]) }));
    }

    @Override protected int semanticMetadata(club.heiqi.qz_architect.blueprint.model.BlueprintState state) {
        String name = state.getType().getPath();
        String shapeName = token(state, "shape");
        int shape = -1;
        for (int i = 0; i < SHAPES.length; i++) if (SHAPES[i].equals(shapeName)) shape = i;
        int limit = name.equals("rail") ? CONNECTIONS.length : 6;
        if (shape < 0 || shape >= limit) return -1;
        if (name.equals("rail")) return shape;
        Boolean powered = bool(state, "powered");
        return powered == null ? -1 : shape | (powered.booleanValue() ? 8 : 0);
    }

    protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        String name = id.getPath();
        if (!("rail".equals(name) || "golden_rail".equals(name) || "detector_rail".equals(name)
            || "activator_rail".equals(name)) || !upright(transform)) return -1;
        boolean regular = "rail".equals(name);
        int shape = regular ? meta : meta & 7;
        int limit = regular ? CONNECTIONS.length : 6;
        if (shape >= limit) return -1;
        int mask = transform.transformDirectionMask(CONNECTIONS[shape]);
        Direction slope = SLOPE[shape] == null ? null : transform.transformDirection(SLOPE[shape]);
        for (int candidate = 0; candidate < limit; candidate++) {
            if (mask == CONNECTIONS[candidate] && slope == SLOPE[candidate]) return candidate | (regular ? 0 : meta & 8);
        }
        return -1;
    }
    @Override protected String restorationProblem(ContentId id, int meta) {
        // onBlockAdded 的检测先于最终 metadata 恢复；重新写回触发位并不续排矿车复检刻。
        if (id.getPath().equals("detector_rail") && (meta & 8) != 0) {
            return "触发中的探测铁轨缺少矿车与复检计划刻，无法可靠恢复: " + id;
        }
        return null;
    }
    private static int bit(Direction direction) { return 1 << direction.getCode(); }
}
