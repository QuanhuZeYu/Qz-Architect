package club.heiqi.qz_architect.client.placement;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.util.MovementInput;
import net.minecraft.util.MovementInputFromOptions;

/**
 * 世界内模式下的玩家移动抑制：把玩家的 {@link MovementInput} 换成"更新后立刻清零"的包装。
 *
 * <p><b>为什么不能只在 tick 末尾清零字段</b>：1.7.10 里 {@code EntityPlayerSP.onLivingUpdate} 每 tick
 * 都调用 {@code movementInput.updatePlayerMoveState()}（{@code MovementInputFromOptions} 内部按
 * <b>当前按下的键</b>重算 moveForward/moveStrafe）。因此在 tick 末尾清零字段会被下一个 tick 的
 * 重算覆盖——**写字段的顺序解决不了这个问题**，必须在"重算"这一步就把它按住。</p>
 *
 * <p><b>做法</b>：换成一个 {@link MovementInput} 装饰器，其 {@code updatePlayerMoveState()} 先委托
 * 原对象（保持原版行为与内部状态），再清零移动分量。1.7.10 没有"玩家输入更新"事件
 * （Forge 10.13.4 的 client event 列表里没有对应项，已核对），所以这是最小且可靠的接法。</p>
 *
 * <p><b>为什么不清零 jump/sneak</b>：本模式借用的是 WASD 与滚轮；跳跃与潜行不参与蓝图位移，
 * 按原样交给玩家（跳跃仍可用来上台阶、潜行仍可用于对齐视线）。这一点写进注释，避免后来者
 * 以为漏了。</p>
 *
 * <p><b>恢复语义</b>：退出模式时把原对象装回去。即使不装回，装饰器也只是"多清一次零"，
 * 不会损坏玩家输入——但装回才能保证"退出后与原版逐字段一致"。</p>
 */
@SideOnly(Side.CLIENT)
public final class PlayerMovementSuppressor extends MovementInput {

    private final MovementInput delegate;

    private PlayerMovementSuppressor(MovementInput delegate) {
        this.delegate = delegate;
    }

    /**
     * 进入抑制：把玩家的 movementInput 换成装饰器。
     *
     * @param player 客户端玩家；为 null 时不做任何事
     */
    public static void install(EntityPlayerSP player) {
        if (player == null || player.movementInput instanceof PlayerMovementSuppressor) {
            return;
        }
        player.movementInput = new PlayerMovementSuppressor(player.movementInput);
    }

    /**
     * 退出抑制：把原对象装回玩家的 movementInput。
     *
     * @param player 客户端玩家；为 null 或未处于抑制态时不做任何事
     */
    public static void uninstall(EntityPlayerSP player) {
        if (player == null || !(player.movementInput instanceof PlayerMovementSuppressor)) {
            return;
        }
        player.movementInput = ((PlayerMovementSuppressor) player.movementInput).delegate;
    }

    /**
     * @param player 客户端玩家
     * @return 是否处于抑制态
     */
    public static boolean isInstalled(EntityPlayerSP player) {
        return player != null && player.movementInput instanceof PlayerMovementSuppressor;
    }

    @Override
    public void updatePlayerMoveState() {
        delegate.updatePlayerMoveState();
        delegate.moveForward = 0.0F;
        delegate.moveStrafe = 0.0F;
        // jump / sneak 原样透传：本模式只借用 WASD 与滚轮
        this.moveForward = 0.0F;
        this.moveStrafe = 0.0F;
        this.jump = delegate.jump;
        this.sneak = delegate.sneak;
    }

    /** @return 被包装的原输入对象（诊断用） */
    public MovementInput getDelegate() {
        return delegate;
    }

    /** 供测试与诊断：原版实现类型即"未被替换"的基准。 */
    static boolean isVanillaInput(MovementInput input) {
        return input instanceof MovementInputFromOptions;
    }
}
