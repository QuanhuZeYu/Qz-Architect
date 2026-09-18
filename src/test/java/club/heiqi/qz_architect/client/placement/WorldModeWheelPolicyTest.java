package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 世界内模式的滚轮归属判定。
 *
 * <p>这条判定的失败形态都很隐蔽：吞早了（未激活也取消）会让玩家的快捷栏滚轮失效，
 * 吞晚了（激活时不取消）会让同一个滚轮既改蓝图又切快捷栏——两者都要真机滚一遍才能发现。
 * 抽成纯函数后可以在这里穷举。</p>
 */
public class WorldModeWheelPolicyTest {

    @Test
    public void consumesOnlyWhenWorldModeIsActiveAndEnvironmentIsComplete() {
        assertTrue("模式激活且环境齐全时应接管滚轮",
            WorldModeWheelPolicy.shouldConsume(120, true, true, true, true, true, true));
        assertTrue("反向滚动同样接管",
            WorldModeWheelPolicy.shouldConsume(-120, true, true, true, true, true, true));

        assertFalse("滚轮没动就不该取消事件",
            WorldModeWheelPolicy.shouldConsume(0, true, true, true, true, true, true));
        assertFalse("模式未激活时必须保持原版语义（切快捷栏）",
            WorldModeWheelPolicy.shouldConsume(120, false, true, true, true, true, true));
        assertFalse("有界面打开时不吞（滚轮归界面）",
            WorldModeWheelPolicy.shouldConsume(120, true, false, true, true, true, true));
        assertFalse("世界不可用时不吞",
            WorldModeWheelPolicy.shouldConsume(120, true, true, false, true, true, true));
        assertFalse("玩家不可用时不吞",
            WorldModeWheelPolicy.shouldConsume(120, true, true, true, false, true, true));
        assertFalse("会话不存在时不吞（模式与会话是两件事）",
            WorldModeWheelPolicy.shouldConsume(120, true, true, true, true, false, true));
        assertFalse("提交中的会话不可编辑：不接管（否则层写入抛异常会被事件总线重抛成崩溃，第 52 路 F-1）",
            WorldModeWheelPolicy.shouldConsume(120, true, true, true, true, true, false));
    }
}
