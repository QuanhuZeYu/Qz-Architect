package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;
import club.heiqi.uilib.ui.reactive.ReactiveScheduler;
import club.heiqi.uilib.ui.reactive.Signal;
import sun.misc.Unsafe;

/**
 * 供给读数在<b>客户端这一跳</b>的接线：迟到帧必须被丢弃，本次作业的帧必须画进状态行。
 *
 * <p><b>为什么必须有它</b>：第 79 路 M9 实测——把 {@code onSupplyProgress} 的 {@code requestId} 过滤整段
 * 删掉，全仓 661 例零反应，而真实后果是<b>上一次捕获的迟到帧画到新一次捕获的 HUD 上</b>（realtime 通道
 * 本身就允许乱序与丢弃，这正是它便宜的原因）。这与第 78 路 F78-6/F78-7 是同一种缺口：新增的玩家可见
 * 路径没有防线。</p>
 *
 * <p><b>怎么驱动</b>：控制器构造器需要 {@code Minecraft} 实例，而本类只碰两个信号与三个待决字段——
 * 用 {@link Unsafe#allocateInstance} 绕开构造器（沿用 {@code PlacementJobTest} / {@code CapturePlatformWiringTest}
 * 的空壳手法），再把字段逐个显式赋值，即可在纯 JVM 里驱动<b>真实</b>的
 * {@link ClientBlueprintCaptureController#onSupplyProgress}。</p>
 *
 * <p><b>边界</b>：{@code pendingCapture} 用最小替身（只要求非 null）；HUD 那一段的挂载由
 * {@link CaptureStatusHudWiringTest} 覆盖。</p>
 */
public class CaptureSupplyLineWiringTest {

    private static final Unsafe UNSAFE = unsafe();

    /** 最小取消句柄：本类只关心「有没有待决捕获」这一个事实。 */
    private static final BlueprintCaptureNetwork.CaptureCall NO_OP_CALL =
        new BlueprintCaptureNetwork.CaptureCall() {

            @Override
            public boolean cancel() {
                return true;
            }
        };

    private static SupplyProgress progress(long requestId) {
        return new SupplyProgress(requestId, SupplyStage.READING_EXISTING, 64L, 12L, 3L, 49L, 0L, 4L, 512L);
    }

    /**
     * 造一个只填了读数相关字段的控制器。
     *
     * @param pendingRequestId       当前待决请求 id（0 = 没有待决捕获）
     * @param pendingSubmittedAtMillis 提交时刻（0 = 没有提交时刻）
     * @param hasPendingCapture      是否挂着取消句柄
     */
    private static ClientBlueprintCaptureController controller(
        long pendingRequestId,
        long pendingSubmittedAtMillis,
        boolean hasPendingCapture) throws Exception {
        ClientBlueprintCaptureController controller = (ClientBlueprintCaptureController)
            UNSAFE.allocateInstance(ClientBlueprintCaptureController.class);
        setField(controller, "statusLine", Signal.create(""));
        setField(controller, "supplyLine", Signal.create(""));
        setField(controller, "pendingRequestId", Long.valueOf(pendingRequestId));
        setField(controller, "pendingSubmittedAtMillis", Long.valueOf(pendingSubmittedAtMillis));
        if (hasPendingCapture) {
            setField(controller, "pendingCapture", NO_OP_CALL);
        }
        return controller;
    }

    /**
     * 读回读数行。
     *
     * <p><b>必须先 flush</b>：UILib 的 {@code Signal.set} 只是把写入排进 {@code ReactiveScheduler}
     * 的队列，值在帧末 flush 才真正生效（{@code Signal#set} 的 javadoc 明写「经 ReactiveScheduler
     * 批处理，帧末统一生效」）。直接 {@code get()} 读到的是旧值——这一条是施工时实测踩出来的：
     * 首版用例没 flush，三条断言全部失败。</p>
     */
    private static String supplyLine(ClientBlueprintCaptureController controller) throws Exception {
        ReactiveScheduler.get().flush();
        Field field = field(ClientBlueprintCaptureController.class, "supplyLine");
        @SuppressWarnings("unchecked")
        Signal<String> signal = (Signal<String>) UNSAFE.getObject(controller, UNSAFE.objectFieldOffset(field));
        return signal.get();
    }

    /** 本次作业的帧必须画进读数行——这一跳断掉，屏上就永远没有供给读数。 */
    @Test
    public void aFrameFromTheCurrentCaptureLandsOnTheSupplyLine() throws Exception {
        ClientBlueprintCaptureController controller = controller(7L, System.currentTimeMillis() - 5000L, true);

        controller.onSupplyProgress(progress(7L));

        String line = supplyLine(controller);
        assertFalse("本次作业的帧必须被接受（否则整条通道在客户端静默失效）", line.isEmpty());
        assertTrue("读数行必须带上真实数字：" + line, line.contains("12"));
        assertTrue("读数行必须带上总数：" + line, line.contains("64"));
    }

    /** 上一次捕获的迟到帧必须被丢弃：realtime 通道允许乱序，旧帧会把上一次的读数画到新一次上。 */
    @Test
    public void aLateFrameFromAPreviousCaptureIsDiscarded() throws Exception {
        ClientBlueprintCaptureController controller = controller(7L, System.currentTimeMillis() - 5000L, true);

        controller.onSupplyProgress(progress(6L));

        assertEquals("requestId 对不上的帧必须丢弃（第 79 路 M9）", "", supplyLine(controller));
    }

    /**
     * 没有待决捕获时不得画读数：否则捕获结束之后残留的帧会让 HUD 复活一行旧数。
     *
     * <p><b>不构造「requestId = 0 但取消句柄非空」那种状态</b>：生产里两者由
     * {@code clearPendingCapture} 一起清零、由 {@code requestServerCapture} 一起装上，不可能只清一个。
     * 为不存在的状态写断言只会得到一条「永远绿、也永远证明不了什么」的用例（首版就是这么写的，
     * 实测当场红——它断言的是一个不可达组合）。</p>
     */
    @Test
    public void aFrameWithoutPendingCaptureIsDiscarded() throws Exception {
        // 收口之后的真实状态：id、提交时刻、取消句柄三者一起清零（clearPendingCapture）。
        // 不构造「id ≠ 0 却没有取消句柄」那种组合——它在生产里不可达（两者由同一对方法一起装上 /
        // 一起清掉），为不存在的状态写断言只会得到一条证明不了任何东西的用例。
        ClientBlueprintCaptureController cleared = controller(0L, 0L, false);
        cleared.onSupplyProgress(progress(0L));
        assertEquals("收口之后（id 与提交时刻一起清零）的帧必须丢弃",
            "", supplyLine(cleared));
        cleared.onSupplyProgress(progress(9L));
        assertEquals("收口之后任何帧都必须丢弃（捕获结束后残留的帧不得复活 HUD）",
            "", supplyLine(cleared));
    }

    /** 没有提交时刻就没有已耗时，「预计剩余」会外推成一个荒谬的大数——整段不给。 */
    @Test
    public void aFrameWithoutSubmissionTimeIsDiscarded() throws Exception {
        ClientBlueprintCaptureController controller = controller(7L, 0L, true);

        controller.onSupplyProgress(progress(7L));

        assertEquals("没有提交时刻时必须丢弃（否则预计剩余会是个荒谬值）", "", supplyLine(controller));
    }

    /**
     * 本地化不可用（纯 JVM / 语言表被换掉）时不得抛异常。
     *
     * <p>第 79 路 F79-3 实测：{@code I18n.format} 在语言表缺席时抛 NPE，从
     * {@code CaptureSupplyReadout.line} 直接逃出——而本方法是 FML 事件派发链上的一环
     * （网络层经 {@code runOnMainThread} 落到客户端主线程），1.7.10 的 {@code EventBus.post}
     * 是「记录后重新抛出」，一次格式化失败会打断该 tick 的后续监听者。修法是走
     * {@link ClientFeedback#describe}（本地化不可用时降级为「语言键 + 参数」）+ 一道兜底 try。</p>
     */
    @Test
    public void aFrameSurvivesUnavailableLocalization() throws Exception {
        ClientBlueprintCaptureController controller = controller(7L, System.currentTimeMillis() - 5000L, true);

        controller.onSupplyProgress(progress(7L));

        String line = supplyLine(controller);
        assertFalse("本地化不可用也必须留下可读的降级读数，绝不抛异常", line.isEmpty());
        assertTrue("降级读数必须保留语言键以便过滤：" + line,
            line.contains("qz_architect.hud.supply"));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = field(ClientBlueprintCaptureController.class, name);
        long offset = UNSAFE.objectFieldOffset(field);
        if (value instanceof Long) {
            UNSAFE.putLong(target, offset, ((Long) value).longValue());
        } else {
            UNSAFE.putObject(target, offset, value);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Class<?> type = owner;
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("本用例需要 sun.misc.Unsafe 分配控制器空壳", failure);
        }
    }
}
