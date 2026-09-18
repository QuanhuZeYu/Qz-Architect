package club.heiqi.qz_architect.client.placement;

/**
 * 世界内放置模式的<b>输入意图</b> → 蓝图位移的纯映射（无 MC 依赖，可测）。
 *
 * <p><b>用户口径（2026-09-17 裁定）</b>：世界内模式<b>只保留物品入口</b>（指令与快捷键都不保留）；
 * <b>WASD = 屏幕平面上下左右</b>、<b>滚轮 = 视线进深</b>。注意这与"玩家自己走动"是两件事：
 * 世界内模式仍要靠 WASD 调蓝图，玩家移动另由其自身操控（本类不涉及）。</p>
 *
 * <p><b>为什么"屏幕平面"要按相机基算</b>：W 在屏幕上是"向上"，而屏幕上方对应的世界方向取决于
 * 相机的俯仰——平视时是水平前方，低头 90° 时是竖直向上。因此四个键映射到相机的
 * <b>右向量</b>与<b>上向量</b>，滚轮映射到<b>前向量</b>（视线进深）。</p>
 *
 * <p><b>取的轴是"最接近的那个世界轴"</b>：蓝图位移以方块为单位、且既有契约要求单轴移动
 * （见 {@code ClientPlacementSession#movePlayerSpace}），所以把相机基向量<b>量化到主导世界轴</b>——
 * 这与"玩家朝向粗略决定移动方向"的既有手感一致，也避免斜向位移引入半个方块的歧义。</p>
 *
 * <p><b>为什么纯逻辑</b>：方向映射是这种交互最容易出错、又最难在实机上逐格核对的部分
 * （要摆好若干朝向低头抬头各试一遍）。把它抽成纯函数后可以穷举验证：
 * 四个键 × 任意朝向都必须落在<b>互不相同的世界轴</b>上、且俯仰到极限时行为仍然确定。</p>
 */
public final class WorldModeInputMap {

    /** 单轴位移：{@code right} / {@code up} / {@code forward} 三者中恰好一个为 ±1，其余为 0。 */
    public static final class Move {

        private final int right;
        private final int up;
        private final int forward;
        private final String axisLabel;

        private Move(int right, int up, int forward, String axisLabel) {
            this.right = right;
            this.up = up;
            this.forward = forward;
            this.axisLabel = axisLabel;
        }

        /** @return 相机右向分量的符号（-1 / 0 / 1） */
        public int getRight() {
            return right;
        }

        /** @return 相机上向分量的符号（-1 / 0 / 1） */
        public int getUp() {
            return up;
        }

        /** @return 相机前向分量的符号（-1 / 0 / 1） */
        public int getForward() {
            return forward;
        }

        /** @return 该位移对应的世界轴描述（诊断 / 读数用，例如 {@code "+X"}） */
        public String getAxisLabel() {
            return axisLabel;
        }

        @Override
        public String toString() {
            return "Move[" + axisLabel + " right=" + right + " up=" + up + " forward=" + forward + "]";
        }
    }

    /** 世界轴：三轴之一。 */
    private enum Axis {
        X, Y, Z
    }

    private WorldModeInputMap() {}

    /**
     * WASD → 蓝图位移。
     *
     * <p>映射：W/S = 屏幕上下（相机上向量）、A/D = 屏幕左右（相机右向量，A 为负）。
     * 每个方向各自量化到主导世界轴后输出<b>单轴</b>位移。</p>
     *
     * @param forwardKey W 是否按下
     * @param backKey    S 是否按下
     * @param leftKey    A 是否按下
     * @param rightKey   D 是否按下
     * @param yawDegrees 玩家朝向（MC 约定：0 = 南、90 = 西、180 = 北、270 = 东）
     * @param pitchDegrees 玩家俯仰（-90 = 仰视、+90 = 俯视）
     * @return 单轴位移；没有按键按下时返回 null
     * @throws IllegalArgumentException 朝向或俯仰不是有限数
     */
    public static Move wasd(
        boolean forwardKey,
        boolean backKey,
        boolean leftKey,
        boolean rightKey,
        float yawDegrees,
        float pitchDegrees) {
        requireFinite(yawDegrees, "yaw");
        requireFinite(pitchDegrees, "pitch");
        float screenUp = (forwardKey ? 1 : 0) - (backKey ? 1 : 0);
        float screenRight = (rightKey ? 1 : 0) - (leftKey ? 1 : 0);
        if (screenUp == 0.0F && screenRight == 0.0F) {
            return null;
        }
        // 同时按两个方向时只取一个：蓝图的单轴契约不允许对角位移。
        // 取"垂直方向（W/S）优先"——它是最常用的粗调，且与玩家的直觉一致。
        if (screenUp != 0.0F) {
            return dominantAxisOf(cameraUp(yawDegrees, pitchDegrees), screenUp > 0 ? 1 : -1);
        }
        return dominantAxisOf(cameraRight(yawDegrees), screenRight > 0 ? 1 : -1);
    }

    /**
     * 把<b>一次</b>滚轮读取归一成 -1 / 0 / +1。
     *
     * <p>入参是<b>单次事件</b>的原始增量：世界内模式下由 Forge 的 {@code MouseEvent.dwheel} 携带
     * （见 {@code ClientBlueprintPlacementController#onMouseWheel}）。<b>不要</b>把
     * {@code Mouse.getDWheel()} 塞进来——那是全局累积值的<b>消费型</b>读取（LWJGL 2.9.4 反汇编为
     * {@code getstatic dwheel; istore_1; iconst_0; putstatic dwheel; iload_1; ireturn}，读到即清零），
     * 同一表达式读两次会让<b>任何方向</b>都判成 -1（第 51 路审查 BLOCK-1 用真实 LWJGL 反射预置 dwheel
     * 实测：preset=±1/±3/±120 全部得到 -1），而且它与"滚轮切快捷栏"共用同一个全局量、无法按手势归属。
     * 判符号留在这里当纯函数，是为了让这条边界可离线穷举。</p>
     *
     * @param rawWheelDelta 单次事件的原始滚轮增量
     * @return -1 / 0 / +1
     */
    public static int wheelDelta(int rawWheelDelta) {
        if (rawWheelDelta == 0) {
            return 0;
        }
        return rawWheelDelta > 0 ? 1 : -1;
    }

    /**
     * 滚轮 → 蓝图位移（视线进深）。
     *
     * @param wheelDelta 滚轮增量：向上滚为正（推远）、向下滚为负（拉近）
     * @param yawDegrees 玩家朝向
     * @param pitchDegrees 玩家俯仰
     * @return 单轴位移；增量为 0 时返回 null
     * @throws IllegalArgumentException 朝向或俯仰不是有限数
     */
    public static Move wheel(int wheelDelta, float yawDegrees, float pitchDegrees) {
        requireFinite(yawDegrees, "yaw");
        requireFinite(pitchDegrees, "pitch");
        if (wheelDelta == 0) {
            return null;
        }
        return dominantAxisOf(cameraForward(yawDegrees, pitchDegrees), wheelDelta > 0 ? 1 : -1);
    }

    /**
     * 相机前向量（世界坐标）：yaw 0 = 南（+Z），俯仰为正表示向下看。
     *
     * @param yawDegrees   朝向
     * @param pitchDegrees 俯仰
     * @return 单位向量 {x, y, z}
     */
    static float[] cameraForward(float yawDegrees, float pitchDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        double pitch = Math.toRadians(pitchDegrees);
        return new float[] {
            (float) (-Math.sin(yaw) * Math.cos(pitch)),
            (float) (-Math.sin(pitch)),
            (float) (Math.cos(yaw) * Math.cos(pitch))
        };
    }

    /**
     * 相机右向量（与世界 Y 无关，平视时就是玩家的右手方向）。
     *
     * @param yawDegrees 朝向
     * @return 单位向量 {x, y, z}
     */
    static float[] cameraRight(float yawDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        return new float[] { (float) -Math.cos(yaw), 0.0F, (float) -Math.sin(yaw) };
    }

    /**
     * 相机上向量（屏幕上方在世界中的方向；低头时它会指向水平前方）。
     *
     * @param yawDegrees   朝向
     * @param pitchDegrees 俯仰
     * @return 单位向量 {x, y, z}
     */
    static float[] cameraUp(float yawDegrees, float pitchDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        double pitch = Math.toRadians(pitchDegrees);
        return new float[] {
            (float) (-Math.sin(yaw) * Math.sin(pitch)),
            (float) Math.cos(pitch),
            (float) (Math.cos(yaw) * Math.sin(pitch))
        };
    }

    /**
     * 把相机基向量量化到<b>主导世界轴</b>，输出单轴位移。
     *
     * <p>取绝对值最大的分量；<b>并列为最大时按 X &gt; Y &gt; Z 固定次序决出</b>，而不是"看浮点谁大"——
     * 判据必须确定，否则同一朝向在两次调用间可能给出不同轴（浮点并列时尤其明显），
     * 表现为"同一个方向偶尔走错轴"。</p>
     */
    private static Move dominantAxisOf(float[] vector, int sign) {
        float ax = Math.abs(vector[0]);
        float ay = Math.abs(vector[1]);
        float az = Math.abs(vector[2]);
        Axis axis;
        if (ax >= ay && ax >= az) {
            axis = Axis.X;
        } else if (ay >= az) {
            axis = Axis.Y;
        } else {
            axis = Axis.Z;
        }
        float component = axis == Axis.X ? vector[0] : axis == Axis.Y ? vector[1] : vector[2];
        int direction = (component >= 0.0F ? 1 : -1) * sign;
        String label = (direction > 0 ? "+" : "-") + axis.name();
        switch (axis) {
            case X:
                // 相机右/前/上分量：X 轴对应"世界 X"，用 right 承载
                return new Move(direction, 0, 0, label);
            case Y:
                return new Move(0, direction, 0, label);
            default:
                return new Move(0, 0, direction, label);
        }
    }

    private static void requireFinite(float value, String name) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw new IllegalArgumentException("Player " + name + " must be finite");
        }
    }
}
