package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Test;

import club.heiqi.qz_architect.CommonProxy;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;

/**
 * 供给读数「最后一公里」的<b>分派咽喉</b>：一帧 realtime 载荷必须变成代理钩子上的读数。
 *
 * <p><b>为什么必须有它</b>：第 79 路 M10 实测——把网络层里的
 * {@code QzArchitect.proxy.onCaptureSupplyProgress(...)} 调用整段删掉（解码结果直接丢弃），
 * 全仓 661 例<b>零反应</b>，而真实后果是整条通道静默失效：服务端每秒在推、客户端屏上什么都没有。
 * 这正是本仓反复出现的缺口类型（第 78 路 F78-6/F78-7：新增的玩家可见路径没有防线）。</p>
 *
 * <p><b>怎么驱动</b>：{@link BlueprintCaptureNetwork#dispatchProgress(byte[])} 是包内可见的静态方法，
 * 只依赖 {@code QzArchitect.proxy} 这一个静态字段；用例把它临时换成记录器即可断言「解码后的读数有没有
 * 到达钩子」，不必启动 UILib 的 NetService。</p>
 *
 * <p><b>边界</b>：本类只覆盖「字节 → 代理钩子」这一跳。它上游的 realtime 通道注册与
 * {@code runOnMainThread} 线程切换需要活的 UILib 连接，仓内驱动不到（登记为边界）。</p>
 */
public class BlueprintCaptureProgressDispatchTest {

    private final CommonProxy original = QzArchitect.proxy;

    @After
    public void restoreProxy() {
        QzArchitect.proxy = original;
    }

    /** 记录每一帧到达钩子的读数。 */
    private static final class Recorder extends CommonProxy {

        private final List<SupplyProgress> received = new ArrayList<SupplyProgress>();

        @Override
        public void onCaptureSupplyProgress(SupplyProgress progress) {
            received.add(progress);
        }
    }

    private static SupplyProgress sample() {
        return new SupplyProgress(7L, SupplyStage.GENERATING, 40L, 12L, 3L, 25L, 5L, 32L, 64L);
    }

    @Test
    public void aDecodableFrameReachesTheProxyHookWithEveryReadout() throws Exception {
        Recorder recorder = new Recorder();
        QzArchitect.proxy = recorder;

        BlueprintCaptureNetwork.dispatchProgress(
            BlueprintCaptureProtocol.encodeProgressPayload(sample()));

        assertEquals("解码后的读数必须交给代理钩子（这一跳断掉就是整条通道静默失效）",
            1, recorder.received.size());
        SupplyProgress received = recorder.received.get(0);
        assertEquals(7L, received.getRequestId());
        assertEquals(SupplyStage.GENERATING, received.getStage());
        assertEquals(40L, received.getTotal());
        assertEquals(12L, received.getReady());
        assertEquals(3L, received.getLoading());
        assertEquals(25L, received.getWaiting());
        assertEquals(5L, received.getGeneratedChunks());
        assertEquals(32L, received.getCellsDone());
        assertEquals(64L, received.getCellsTotal());
    }

    /** 畸形帧必须<b>丢弃</b>而不是把异常抛给调用方：它跑在客户端主线程的事件派发链上。 */
    @Test
    public void aMalformedFrameIsDiscardedWithoutReachingTheHookOrThrowing() {
        Recorder recorder = new Recorder();
        QzArchitect.proxy = recorder;

        BlueprintCaptureNetwork.dispatchProgress(null);
        BlueprintCaptureNetwork.dispatchProgress(new byte[0]);
        BlueprintCaptureNetwork.dispatchProgress(new byte[] { 1, 2, 3 });

        assertEquals("畸形帧一帧都不得到达钩子", 0, recorder.received.size());
    }

    /**
     * 代理未就绪（dedicated server / 早期启动）时不得抛异常：观测帧的缺失不改业务结论。
     *
     * <p>断言的是「调用没有把异常抛出来」——用 {@code assertThrows} 的反面写法做不到这一点，
     * 而「不抛」正是这条路径的全部契约（静默丢弃）。旧版这里写的是 {@code assertNull(QzArchitect.proxy)}，
     * 那是恒真断言：字段是上一步自己设成 null 的，证明不了任何事。</p>
     */
    @Test
    public void aMissingProxyIsSilentlyDiscarded() throws Exception {
        QzArchitect.proxy = null;

        BlueprintCaptureNetwork.dispatchProgress(
            BlueprintCaptureProtocol.encodeProgressPayload(sample()));

        // 没有异常逃出即为通过；这条路径没有别的可观测后果（静默丢弃是它的设计）
    }

    /** 每帧恰好一次分派：重复调用就是两次（用例名与断言必须一致，否则读代码的人会被名字骗）。 */
    @Test
    public void everyDispatchedFrameProducesExactlyOneHookCall() throws Exception {
        Recorder recorder = new Recorder();
        QzArchitect.proxy = recorder;
        byte[] payload = BlueprintCaptureProtocol.encodeProgressPayload(sample());

        BlueprintCaptureNetwork.dispatchProgress(payload);
        assertEquals("一帧一次", 1, recorder.received.size());

        BlueprintCaptureNetwork.dispatchProgress(payload);
        assertEquals("两帧两次（不得把帧吞掉、也不得重复投递）", 2, recorder.received.size());
    }
}
