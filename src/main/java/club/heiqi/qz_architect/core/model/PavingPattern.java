package club.heiqi.qz_architect.core.model;

/** 铺装只改顶层。周期图案按行求前缀长度，改动尺寸时无需遍历整块地板。 */
public enum PavingPattern {
    PLAIN,
    BORDER,
    CHECKER,
    STRIPES_X,
    STRIPES_Z,
    DIAGONAL,
    BRICK;

    boolean accent(int x, int z, int width, int depth, int scale) {
        switch (this) {
            case PLAIN:
                return false;
            case BORDER:
                return x < scale || x >= width - scale || z < scale || z >= depth - scale;
            case STRIPES_X:
                return (z / scale & 1) != 0;
            default:
                return ((x + offset(z, scale)) / length(scale) & 1) != 0;
        }
    }

    long count(int width, int depth, int scale) {
        if (scale < 1) throw new IllegalArgumentException("铺装间距须为正整数");
        if (this == PLAIN) return 0;
        if (this == BORDER) {
            long inside = Math.max(0, width - 2L * scale) * Math.max(0, depth - 2L * scale);
            return (long) width * depth - inside;
        }
        if (this == STRIPES_X) return (long) prefix(depth, scale) * width;
        long cells = 0;
        int length = length(scale);
        for (int z = 0; z < depth; z++) {
            int start = offset(z, scale);
            cells += prefix(start + width, length) - prefix(start, length);
        }
        return cells;
    }

    // 一周期先主后辅；错缝砖每排平移半砖，斜纹每排平移一格。
    private int offset(int z, int scale) {
        switch (this) {
            case CHECKER:
            case BRICK:
                return z / scale * scale;
            case DIAGONAL:
                return z;
            case STRIPES_Z:
                return 0;
            default:
                throw new AssertionError(this);
        }
    }

    private int length(int scale) {
        return this == BRICK ? scale * 2 : scale;
    }

    private static int prefix(int end, int length) {
        int period = length * 2;
        return end / period * length + Math.max(0, end % period - length);
    }
}
