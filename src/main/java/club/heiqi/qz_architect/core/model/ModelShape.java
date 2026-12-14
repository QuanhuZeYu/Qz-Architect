package club.heiqi.qz_architect.core.model;

/** 水平截面沿 Y 拉伸。坐标、计数和蓝图分页共用同一组闭区间，内孔与外侧都保留现场。 */
public final class ModelShape {

    public final int sizeX, sizeY, sizeZ;
    public final long blocks, accents;
    private final int radius, innerRadius;
    private final PavingPattern pattern;
    private final int scale;
    private final RoadFootprint road;

    public static ModelShape floor(int width, int depth, int thickness, PavingPattern pattern, int scale) {
        return new ModelShape(width, thickness, depth, -1, -1, pattern, scale, null);
    }

    public static ModelShape road(RoadFootprint road, int thickness) {
        return new ModelShape(road.sizeX, thickness, road.sizeZ, -1, -1, PavingPattern.PLAIN, 1, road);
    }

    public static ModelShape wall(int length, int height, int thickness, boolean alongZ) {
        return new ModelShape(alongZ ? thickness : length, height, alongZ ? length : thickness, -1, -1);
    }

    /** 半径从中心格向外计，壁厚为零表示实心。 */
    public static ModelShape cylinder(int radius, int height, int shell) {
        if (radius < 1 || shell < 0 || shell > radius) throw new IllegalArgumentException("圆柱半径或壁厚无效");
        int diameter = Math.addExact(Math.multiplyExact(radius, 2), 1);
        return new ModelShape(diameter, height, diameter, radius, shell == 0 ? -1 : radius - shell);
    }

    private ModelShape(int x, int y, int z, int radius, int innerRadius) {
        this(x, y, z, radius, innerRadius, PavingPattern.PLAIN, 1, null);
    }

    private ModelShape(int x, int y, int z, int radius, int innerRadius, PavingPattern pattern, int scale,
        RoadFootprint road) {
        if (x < 1 || y < 1 || z < 1) throw new IllegalArgumentException("尺寸须为正整数");
        sizeX = x;
        sizeY = y;
        sizeZ = z;
        this.radius = radius;
        this.innerRadius = innerRadius;
        this.pattern = pattern;
        this.scale = scale;
        this.road = road;
        long area = road != null ? road.area : radius < 0 ? (long) x * z : disk(radius) - disk(innerRadius);
        accents = road != null ? road.borderArea : pattern.count(x, z, scale);
        blocks = Math.multiplyExact(area, y);
    }

    // 格心在半径 r + 0.5 以内，即整数距离平方不超过 r² + r。
    private static long squared(int r) {
        return (long) r * (r + 1);
    }

    private static long disk(int r) {
        if (r < 0) return 0;
        long cells = 0;
        int half = r;
        for (int row = 0; row <= r; row++) {
            while ((long) half * half + (long) row * row > squared(r)) half--;
            cells += (2L * half + 1) * (row == 0 ? 1 : 2);
        }
        return cells;
    }

    public boolean contains(int x, int z) {
        if (x < 0 || x >= sizeX || z < 0 || z >= sizeZ) return false;
        if (road != null) return road.contains(x, z);
        if (radius < 0) return true;
        long dx = x - radius, dz = z - radius;
        long distance = dx * dx + dz * dz;
        return distance <= squared(radius) && (innerRadius < 0 || distance > squared(innerRadius));
    }

    /** 只查询截面内的顶层格；底下各层都铺主材。 */
    public boolean accent(int x, int z) {
        return road != null ? road.border(x, z) : pattern.accent(x, z, sizeX, sizeZ, scale);
    }
}
