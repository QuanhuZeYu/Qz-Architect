package club.heiqi.qz_architect.core.space;

/**
 * 方块边界采用整数坐标，实例通过带符号轴置换与固定锚点引用本体。
 * 镜像格位取八个边界的最小值，负向轴据此相对连续点减一格。
 */
public final class SpatialTransform {

    public enum Axis {
        X,
        Y,
        Z
    }

    public enum Frame {
        WORLD,
        LOCAL
    }

    private final long[] localAnchor, worldAnchor;
    private static final long[] ORIGIN = { 0, 0, 0 };
    // 每个世界轴指向一个局部轴，符号表示朝向；恒为带符号的置换。
    private final int[] axes, signs;

    private SpatialTransform(long[] local, long[] world, int[] axes, int[] signs) {
        localAnchor = local;
        worldAnchor = world;
        this.axes = axes;
        this.signs = signs;
    }

    public static SpatialTransform identity(long sx, long sy, long sz) {
        long[] anchor = center(sx, sy, sz);
        return new SpatialTransform(anchor, anchor.clone(), new int[] { 0, 1, 2 }, new int[] { 1, 1, 1 });
    }

    private static long[] center(long sx, long sy, long sz) {
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new IllegalArgumentException("非法蓝图尺寸");
        return new long[] { sx / 2, sy / 2, sz / 2 };
    }

    /** 持久化表示以独立数组返回，每个世界轴映射为 signed(局部轴序号 + 1)。 */
    public int[] basis() {
        return new int[] { signs[0] * (axes[0] + 1), signs[1] * (axes[1] + 1), signs[2] * (axes[2] + 1) };
    }

    public static SpatialTransform restore(long sx, long sy, long sz, long worldX, long worldY, long worldZ,
        int[] basis) {
        if (basis == null || basis.length != 3) throw new IllegalArgumentException("非法轴映射");
        long[] local = center(sx, sy, sz);
        int[] axes = new int[3], signs = new int[3];
        boolean[] seen = new boolean[3];
        for (int i = 0; i < 3; i++) {
            int value = basis[i];
            if (value == 0 || value < -3 || value > 3) throw new IllegalArgumentException("非法轴映射");
            int axis = Math.abs(value) - 1;
            if (seen[axis]) throw new IllegalArgumentException("重复轴映射");
            seen[axis] = true;
            axes[i] = axis;
            signs[i] = value > 0 ? 1 : -1;
        }
        return new SpatialTransform(local, new long[] { worldX, worldY, worldZ }, axes, signs);
    }

    /** 共同属性只消费绕原点的姿态，位置与组成关系仍使用完整变换。 */
    public SpatialTransform orientation() {
        if (localAnchor[0] == 0 && localAnchor[1] == 0 && localAnchor[2] == 0
            && worldAnchor[0] == 0 && worldAnchor[1] == 0 && worldAnchor[2] == 0) return this;
        return new SpatialTransform(ORIGIN, ORIGIN, axes, signs);
    }

    /**
     * 仅供直立部件选择朝向，不用于格位、连续点或连接。保留仍在水平面上的轴；
     * 上下反射只去掉竖轴符号，侧倒则绕未倾斜的水平轴转回直立，保留原手性。
     */
    public SpatialTransform uprightOrientation() {
        if (axes[1] == 1 && signs[1] == 1) return orientation();
        int[] levelAxes = axes.clone();
        int[] levelSigns = signs.clone();
        if (axes[1] != 1) {
            int side = axes[0] == 1 ? 0 : 2;
            levelAxes[side] = axes[1];
            levelSigns[side] = -signs[side] * signs[1];
        }
        levelAxes[1] = 1;
        levelSigns[1] = 1;
        return new SpatialTransform(ORIGIN, ORIGIN, levelAxes, levelSigns);
    }

    /** 局部正轴在世界中的带符号轴号，编码与 basis 一致，映射方向相反。 */
    int worldAxis(int local) {
        int world = axes[0] == local ? 0 : axes[1] == local ? 1 : 2;
        return signs[world] * (world + 1);
    }

    /** 朝向保持来源基底时只包含平移，原始快照复原沿用这一能力边界。 */
    public boolean isTranslation() {
        return axes[0] == 0 && axes[1] == 1 && axes[2] == 2 && signs[0] == 1 && signs[1] == 1 && signs[2] == 1;
    }

    /** 恢复来源朝向，保留局部锚点与世界锚点。 */
    public SpatialTransform resetOrientation() {
        return new SpatialTransform(localAnchor, worldAnchor, new int[] { 0, 1, 2 }, new int[] { 1, 1, 1 });
    }

    public long anchor(Axis axis) {
        return worldAnchor[axis.ordinal()];
    }

    /** 局部锚格经与内容相同的映射落在世界；反向轴的格位起点不同于连续锚点。 */
    public long[] anchorCell() {
        return cell(localAnchor[0], localAnchor[1], localAnchor[2]);
    }

    public SpatialTransform move(long x, long y, long z) {
        return new SpatialTransform(localAnchor, new long[] { x, y, z }, axes, signs);
    }

    /** 让指定局部格对准目标世界格。旋转与镜像先决定轴向，再用格位起点修正锚点，保留连续点的约定。 */
    public SpatialTransform alignCell(long x, long y, long z, long worldX, long worldY, long worldZ) {
        long[] offset = move(0, 0, 0).cell(x, y, z);
        return move(Math.subtractExact(worldX, offset[0]), Math.subtractExact(worldY, offset[1]),
            Math.subtractExact(worldZ, offset[2]));
    }

    public SpatialTransform translate(long x, long y, long z, Frame frame) {
        long[] delta = { x, y, z }, target = new long[3];
        for (int i = 0; i < 3; i++) {
            long amount = frame == Frame.WORLD ? delta[i] : signed(delta[axes[i]], signs[i]);
            target[i] = Math.addExact(worldAnchor[i], amount);
        }
        return new SpatialTransform(localAnchor, target, axes, signs);
    }

    public long[] cell(long x, long y, long z) {
        long[] input = { x, y, z }, output = new long[3];
        for (int i = 0; i < 3; i++) {
            long delta = Math.subtractExact(input[axes[i]], localAnchor[axes[i]]);
            output[i] = Math.addExact(worldAnchor[i], signed(delta, signs[i]));
            if (signs[i] < 0) output[i] = Math.subtractExact(output[i], 1);
        }
        return output;
    }

    public double[] point(double x, double y, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
            throw new IllegalArgumentException("非法位置");
        double[] input = { x, y, z }, output = new double[3];
        for (int i = 0; i < 3; i++) output[i] = worldAnchor[i] + signs[i] * (input[axes[i]] - localAnchor[axes[i]]);
        return output;
    }

    public double[] direction(double x, double y, double z) {
        double[] input = { x, y, z };
        return new double[] { signs[0] * input[axes[0]], signs[1] * input[axes[1]], signs[2] * input[axes[2]] };
    }

    public long[] inverseCell(long x, long y, long z) {
        long[] input = { x, y, z }, output = new long[3];
        for (int i = 0; i < 3; i++) {
            long delta = Math.subtractExact(input[i], worldAnchor[i]);
            if (signs[i] < 0) delta = Math.addExact(delta, 1);
            output[axes[i]] = Math.addExact(localAnchor[axes[i]], signed(delta, signs[i]));
        }
        return output;
    }

    public SpatialTransform mirror(Axis axis, Frame frame) {
        int[] nextSigns = signs.clone();
        int axisIndex = axis.ordinal();
        for (int i = 0; i < 3; i++) if ((frame == Frame.WORLD ? i : axes[i]) == axisIndex) nextSigns[i] = -nextSigns[i];
        return new SpatialTransform(localAnchor, worldAnchor, axes, nextSigns);
    }

    /** 按右手规则绕所选正轴旋转；局部轴含当前镜像后的朝向。 */
    public SpatialTransform rotate(Axis axis, int quarterTurns, Frame frame) {
        int turns = Math.floorMod(quarterTurns, 4);
        if (frame == Frame.LOCAL) {
            // 反射后的局部基底可能为左手系，局部旋转按实际轴向和符号换算为世界轴右手旋转。
            for (int world = 0; world < 3; world++) if (axes[world] == axis.ordinal())
                return rotate(Axis.values()[world], signs[world] * turns, Frame.WORLD);
        }
        SpatialTransform result = this;
        for (int count = turns; count > 0; count--) result = result.quarter(axis.ordinal());
        return result;
    }

    private SpatialTransform quarter(int axis) {
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        int[] nextAxes = axes.clone(), nextSigns = signs.clone();
        nextAxes[a] = axes[b];
        nextSigns[a] = -signs[b];
        nextAxes[b] = axes[a];
        nextSigns[b] = signs[a];
        return new SpatialTransform(localAnchor, worldAnchor, nextAxes, nextSigns);
    }

    private static long signed(long value, int sign) {
        return sign > 0 ? value : Math.negateExact(value);
    }
}
