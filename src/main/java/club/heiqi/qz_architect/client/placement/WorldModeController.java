package club.heiqi.qz_architect.client.placement;

import java.util.Objects;

/**
 * 世界内放置模式的<b>状态与输入判定</b>（不含按键读取与渲染，故可测）。
 *
 * <p><b>用户口径（2026-09-17 裁定④）</b>：世界内模式<b>只保留物品入口</b>（指令与快捷键都不保留）；
 * <b>WASD = 屏幕平面上下左右</b>、<b>滚轮 = 视线进深</b>。</p>
 *
 * <p><b>为什么把"读键"与"判定"分开</b>：本类只接收一个输入快照（哪些键按下、滚轮增量、朝向），
 * 判定要不要位移、走哪个轴、以及<b>玩家本体的移动是否要被抑制</b>。按键读取放在调用方
 * （{@code ClientBlueprintPlacementController} 每 tick 采一次快照），于是"模式语义"可以离线验证——
 * 而它在实机上要摆好若干朝向、低头抬头各试一遍才能核对。</p>
 *
 * <p><b>为什么必须抑制玩家移动</b>：世界内模式下 WASD 被借给蓝图，若同时仍然驱动玩家，
 * 人会一边走一边推蓝图（原地面板打开时天然屏蔽了走动，本模式没有这层屏蔽）。
 * 抑制是"把这一 tick 的移动意图清零"，不是禁用按键——松开即恢复，无需改键位或状态机。</p>
 */
public final class WorldModeController {

    /** 一次输入快照：只描述事实，不含任何判定。 */
    public static final class Snapshot {

        private final boolean forward;
        private final boolean back;
        private final boolean left;
        private final boolean right;
        private final int wheelDelta;
        private final float yawDegrees;
        private final float pitchDegrees;
        private final boolean jump;
        private final boolean layerModifier;

        /**
         * @param forward       W
         * @param back          S
         * @param left          A
         * @param right         D
         * @param wheelDelta    本 tick 滚轮增量（正 = 向上滚）
         * @param yawDegrees    玩家朝向
         * @param pitchDegrees  玩家俯仰
         * @param jump          跳跃键
         */
        public Snapshot(
            boolean forward,
            boolean back,
            boolean left,
            boolean right,
            int wheelDelta,
            float yawDegrees,
            float pitchDegrees,
            boolean jump,
            boolean layerModifier) {
            this.forward = forward;
            this.back = back;
            this.left = left;
            this.right = right;
            this.wheelDelta = wheelDelta;
            this.yawDegrees = yawDegrees;
            this.pitchDegrees = pitchDegrees;
            this.jump = jump;
            this.layerModifier = layerModifier;
        }

        /** @return W 是否按下 */
        public boolean isForward() {
            return forward;
        }

        /** @return S 是否按下 */
        public boolean isBack() {
            return back;
        }

        /** @return A 是否按下 */
        public boolean isLeft() {
            return left;
        }

        /** @return D 是否按下 */
        public boolean isRight() {
            return right;
        }

        /** @return 滚轮增量 */
        public int getWheelDelta() {
            return wheelDelta;
        }

        /** @return 朝向 */
        public float getYawDegrees() {
            return yawDegrees;
        }

        /** @return 俯仰 */
        public float getPitchDegrees() {
            return pitchDegrees;
        }

        /** @return 跳跃键是否按下 */
        public boolean isJump() {
            return jump;
        }

        /**
         * @return 层高微调修饰键（Ctrl）是否按下。按住它滚轮<b>不再移动蓝图</b>，而是把已设的层区间
         *     沿其轴整体平移一格——P2-1 非模态化原型的第二步（只读 HUD 层读数已存在，见
         *     {@code refreshWorldModeLine}），不动宿主输入边界（Q3 已批准的形态见工作站已裁定建议件 §P2-1）。
         */
        public boolean isLayerModifier() {
            return layerModifier;
        }
    }

    /** 一次判定的结果：要不要位移、以及是否应抑制玩家移动。 */
    public static final class Decision {

        private final WorldModeInputMap.Move move;
        private final boolean suppressMovement;
        private final int layerStep;

        private Decision(WorldModeInputMap.Move move, boolean suppressMovement, int layerStep) {
            this.move = move;
            this.suppressMovement = suppressMovement;
            this.layerStep = layerStep;
        }

        /** @return 蓝图位移；无位移时为 null */
        public WorldModeInputMap.Move getMove() {
            return move;
        }

        /** @return 是否应把玩家本 tick 的移动意图清零 */
        public boolean isSuppressMovement() {
            return suppressMovement;
        }

        /** @return 层区间平移步数（0 = 本次不调层）；与 {@link #getMove()} 互斥 */
        public int getLayerStep() {
            return layerStep;
        }
    }

    private final int moveStep;

    private boolean active;

    /**
     * @param moveStep 每次位移的格数步长（≥1）；与面板上的步长档位同一语义
     * @throws IllegalArgumentException 步长小于 1
     */
    public WorldModeController(int moveStep) {
        if (moveStep < 1) {
            throw new IllegalArgumentException("World-mode move step must be at least 1");
        }
        this.moveStep = moveStep;
    }

    /** @return 是否处于世界内模式 */
    public boolean isActive() {
        return active;
    }

    /** 进入世界内模式。 */
    public void enter() {
        active = true;
    }

    /** 退出世界内模式。 */
    public void exit() {
        active = false;
    }

    /**
     * 切换模式。
     *
     * @return 切换后是否处于世界内模式
     */
    public boolean toggle() {
        active = !active;
        return active;
    }

    /** @return 步长 */
    public int getMoveStep() {
        return moveStep;
    }

    /**
     * 判定一次输入。
     *
     * <p>不在世界内模式时返回 null——调用方据此完全跳过（不位移、不抑制玩家移动），
     * 由调用方保证"非模式态不做任何干预"。</p>
     *
     * @param snapshot 输入快照
     * @return 判定结果；未激活时 null
     */
    public Decision decide(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!active) {
            return null;
        }
        // 修饰键 + 滚轮 = 层高微调（滚轮这一格借给层，不再借给蓝图位移：一次 tick 只做一件事）
        if (snapshot.isLayerModifier()) {
            if (snapshot.getWheelDelta() != 0) {
                return new Decision(null, true, snapshot.getWheelDelta() > 0 ? 1 : -1);
            }
            // 只按修饰键不滚轮：不位移也不调层，但仍抑制玩家移动——与世界内模式的既有语义一致
            return new Decision(null, true, 0);
        }
        // 滚轮优先于 WASD：一次 tick 里通常只有一个来源有变化，而滚轮是"移动一次"的离散事件，
        // 若被同时按下的 WASD 吃掉，快速滚动会被吞掉
        WorldModeInputMap.Move wheel = WorldModeInputMap.wheel(
            snapshot.getWheelDelta(), snapshot.getYawDegrees(), snapshot.getPitchDegrees());
        if (wheel != null) {
            return new Decision(wheel, true, 0);
        }
        WorldModeInputMap.Move wasd = WorldModeInputMap.wasd(
            snapshot.isForward(),
            snapshot.isBack(),
            snapshot.isLeft(),
            snapshot.isRight(),
            snapshot.getYawDegrees(),
            snapshot.getPitchDegrees());
        return new Decision(wasd, true, 0);
    }
}
