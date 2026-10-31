/*
 * The MIT License (MIT) Copyright (c) 2014 Ordinastie
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"), to deal in the Software without restriction, including without limitation
 * the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software,
 * and to permit persons to whom the Software is furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all copies or substantial portions
 * of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
 * IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE
 * OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package club.heiqi.qz_architect.client.appearance;

import net.minecraft.nbt.NBTTagCompound;

/** 从 1.19.11-GTNH 的 movement 移植端态；矩阵为行优先仿射 3×4，按源码顺序右乘。 */
final class MalisisDoorsDoorMovement {

    static final double WIDTH = 3D / 16D;
    private static final double HINGE = .5D - WIDTH / 2D;

    private MalisisDoorsDoorMovement() {}

    /** NBT 未保存 elapsed；OPENING 归到 OPENED，CLOSING 归到 CLOSED，无 NBT 时使用 metadata。 */
    static boolean opened(NBTTagCompound data, int metadata) {
        if (data == null || !data.hasKey("state")) return (metadata & 4) != 0;
        int state = data.getInteger("state");
        if (state < 0 || state > 3) throw new IllegalArgumentException("MalisisDoors state: " + state);
        return state >= 2;
    }

    static boolean supported(String id) {
        switch (id) {
            case "rotating_door":
            case "sliding_door":
            case "sliding_up_door":
            case "sliding_split_door":
            case "vault_door":
            case "rotating_split_door":
            case "sliding_4ways":
            case "rotating_4ways":
            case "rotate_around":
            case "rotate_slide":
            case "rotate_place":
            case "curtain":
            case "vanishing_door":
            case "spinning_door":
            case "spinning_around_door":
            case "double_slide_left":
            case "double_slide_right":
            case "double_rotate_left":
            case "double_rotate_right":
                return true;
            default:
                return false;
        }
    }

    static boolean invisible(String id, boolean open) {
        return open && ("vanishing_door".equals(id) || "spinning_door".equals(id) || "spinning_around_door".equals(id));
    }

    static double[] door(String id, boolean open, boolean reversed, boolean top) {
        if (!supported(id)) throw new IllegalArgumentException("MalisisDoors movement: " + id);
        if (!open) return identity();
        double sign = reversed ? -1 : 1;
        switch (id) {
            case "rotating_door":
                return rotate(90 * sign, 1, .5 + sign * HINGE, .5, WIDTH / 2);
            case "sliding_door":
                return translate(sign * (1 - WIDTH), 0, 0);
            case "sliding_up_door":
                return translate(0, 2 - WIDTH, 0);
            case "sliding_split_door":
                return translate(0, top ? 1 - WIDTH : -1.1D, 0);
            case "sliding_4ways":
                return top != reversed ? translate(0, sign * (1 - WIDTH), 0) : translate(sign * (1 - WIDTH), 0, 0);
            case "rotating_split_door":
                return rotate(top ? -90 : 90, 0, .5, top ? 2 - WIDTH / 2 : WIDTH / 2, WIDTH / 2);
            case "rotating_4ways":
                return rotate(
                    top ? -90 : 90,
                    top != reversed ? 0 : 1,
                    .5 + sign * HINGE,
                    top ? 2 - WIDTH / 2 : WIDTH / 2,
                    WIDTH / 2);
            case "vault_door":
                return rotate(-90, 2, .5 + sign * HINGE, top ? 2 - WIDTH / 2 : WIDTH / 2, .5);
            case "rotate_around":
                return rotate(-90 * sign, 1, .5, .5, .5);
            case "rotate_slide":
                return multiply(
                    rotate(-90 * sign, 1, .5 + sign * HINGE, .5, WIDTH / 2),
                    translate(sign * (1 - WIDTH), 0, 0));
            case "rotate_place":
                return multiply(rotate(90 * sign, 1, .5, .5, 0), translate(0, 0, .5 - WIDTH));
            case "double_slide_left":
            case "double_slide_right": {
                boolean right = id.endsWith("right");
                return translate((right ? -1 : 1) * (1 - WIDTH + (reversed != right ? 1 : 0)), 0, 0);
            }
            case "double_rotate_left":
            case "double_rotate_right": {
                boolean right = id.endsWith("right");
                double[] rotation = door("rotating_door", true, reversed, top);
                return reversed == right ? rotation
                    : multiply(translate((right ? -1 : 1) * (2 - WIDTH), 0, 0), rotation);
            }
            default:
                return identity(); // 帘使用顶点形变；消失和缩零由调用方省略不可见面。
        }
    }

    static double[] orientation(int direction) {
        return rotate(direction == 0 ? 90 : direction == 2 ? -90 : direction == 3 ? 180 : 0, 1, .5, .5, .5);
    }

    static double[] identity() {
        return new double[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0 };
    }

    static double[] translate(double x, double y, double z) {
        return new double[] { 1, 0, 0, x, 0, 1, 0, y, 0, 0, 1, z };
    }

    static double[] multiply(double[] a, double[] b) {
        double[] result = new double[12];
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++)
                for (int k = 0; k < 3; k++) result[row * 4 + col] += a[row * 4 + k] * b[k * 4 + col];
            result[row * 4 + 3] = a[row * 4 + 3];
            for (int k = 0; k < 3; k++) result[row * 4 + 3] += a[row * 4 + k] * b[k * 4 + 3];
        }
        return result;
    }

    /** axis: 0=X，1=Y，2=Z；pivot 使用绝对局部坐标，已包含源码隐含的 .5 中心。 */
    static double[] rotate(double angle, int axis, double x, double y, double z) {
        double radians = Math.toRadians(angle), c = Math.cos(radians), s = Math.sin(radians);
        double[] rotation = identity();
        if (axis == 0) {
            rotation[5] = c;
            rotation[6] = -s;
            rotation[9] = s;
            rotation[10] = c;
        } else if (axis == 1) {
            rotation[0] = c;
            rotation[2] = s;
            rotation[8] = -s;
            rotation[10] = c;
        } else {
            rotation[0] = c;
            rotation[1] = -s;
            rotation[4] = s;
            rotation[5] = c;
        }
        return multiply(translate(x, y, z), multiply(rotation, translate(-x, -y, -z)));
    }
}
