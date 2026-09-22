package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 创建扩展点的链语义：<b>按注册顺序询问、第一个返回非 null 的胜出、就短不再问</b>。
 *
 * <p>为什么这几条值得测：内置原版实现靠「{@code loadComplete} 最后注册」取得兜底位置，
 * 「第三方可接管」完全是顺序的产物——顺序一旦被改动（例如有人把内置提到最前），第三方注册了也永远
 * 轮不到，而那种退化在日常使用里表现为「我的插件没生效」，很难归因。这里把顺序与短路钉住。</p>
 *
 * <p><b>本类会向进程级注册表添加常驻条目</b>（该注册表没有 unregister 通道），且留下的条目里有两个
 * 「总是接管」——因此断言<b>依赖「本类是本 JVM 内第一次注册捕获链」</b>：同一 JVM 里把本类跑第二遍必然
 * 失败（第二遍注册的第三方排在遗留的「总是接管」者之后，永远轮不到）。Gradle 一个类只跑一次，不受影响；
 * 将来若有别的测试类要在捕获链上断言，必须先考虑这份残留。独立审查实测：本类给进程级链留下 5 个条目，
 * 其中 3 个总是接管。</p>
 *
 * <p>另有一处如实登记：「链全空时返回 null」这条分支在进程内注册之后不可复现（内置贡献者注册后它也不会
 * 再发生），故不单独断言——独立审查的对应变异在这一点上存活，属登记内的已知空缺，不是假防线。</p>
 */
public class BlueprintCaptureAdaptersTest {

    private static final BlueprintHeader HEADER = header("Capture");
    private static final StubCellSource SOURCE = new StubCellSource();

    /** 来源桩同时用于选择顺序与授权范围的回归检查，不参与 cell 读取。 */
    private static final class StubCellSource implements CellSource {

        private long cellCount = HEADER.getCellCount();

        @Override
        public BlueprintHeader getHeader() {
            // 相等但不是同一个对象，来源接纳必须按值判定。
            return header("Capture");
        }

        @Override
        public long getCellCount() {
            return cellCount;
        }

        @Override
        public CubicCell getCell(long cellIndex) {
            return null;
        }
    }

    private static BlueprintHeader header(String name) {
        return new BlueprintHeader(ContentId.parse("test:capture"), name, 1, 1, 1);
    }

    @Test
    public void asksInRegistrationOrderAndStopsAtTheFirstNonNull() throws IOException {
        final List<String> asked = new ArrayList<String>();
        BlueprintCaptureAdapters.register(adapter("test:third_party", asked, null));
        BlueprintCaptureAdapters.register(adapter("test:builtin", asked, SOURCE));

        CellSource result = BlueprintCaptureAdapters.capture(HEADER, null, null);

        assertEquals("必须按注册顺序询问：先第三方、后内置", Arrays.asList("test:third_party", "test:builtin"), asked);
        assertSame("第一个返回非 null 的适配器胜出", SOURCE, result);

        // 短路：再加一个「总是接管」的适配器，它排在后面，因此这一次也不该被问到
        asked.clear();
        BlueprintCaptureAdapters.register(adapter("test:greedy", asked, SOURCE));
        assertSame("已有人接管时结果不变", SOURCE, BlueprintCaptureAdapters.capture(HEADER, null, null));
        assertEquals("已有人接管后不得继续问后面的适配器",
            Arrays.asList("test:third_party", "test:builtin"), asked);

        // 返回头部不能改变本次授权元数据；拒绝后不得询问 greedy。
        asked.clear();
        assertThrows(IOException.class, () -> BlueprintCaptureAdapters.capture(header("Changed"), null, null));
        assertEquals(Arrays.asList("test:third_party", "test:builtin"), asked);

        // 头部相等仍不能接受另一个 cell 范围；与成功路径复用同一注册链，避免静态注册残留。
        asked.clear();
        SOURCE.cellCount = 0;
        try {
            assertThrows(IOException.class, () -> BlueprintCaptureAdapters.capture(HEADER, null, null));
            assertEquals(Arrays.asList("test:third_party", "test:builtin"), asked);
        } finally {
            SOURCE.cellCount = HEADER.getCellCount();
        }
    }

    @Test
    public void rejectsNullAndDuplicateRegistrations() {
        assertThrows("不得注册 null 适配器", IllegalArgumentException.class,
            () -> BlueprintCaptureAdapters.register(null));

        final BlueprintCaptureAdapter once = adapter("test:once", new ArrayList<String>(), SOURCE);
        BlueprintCaptureAdapters.register(once);
        assertThrows("同一个实例不得重复注册", IllegalStateException.class,
            () -> BlueprintCaptureAdapters.register(once));
    }

    @Test
    public void describeAndRegisteredExposeTheChain() {
        BlueprintCaptureAdapters.register(adapter("test:described", new ArrayList<String>(), null));

        Map<String, String> snapshot = BlueprintCaptureAdapters.describe();

        assertTrue("诊断快照必须列出本扩展点的适配器：" + snapshot,
            snapshot.toString().contains("test:described"));
        assertTrue("registered() 必须包含刚注册的适配器：" + BlueprintCaptureAdapters.registered(),
            BlueprintCaptureAdapters.registered().toString().contains("test:described"));
        assertFalse("冻结之前 isFrozen 必须为 false", BlueprintCaptureAdapters.isFrozen());
    }

    /** 记录被问过的 id；{@code result} 为 null 表示「不接管」。 */
    private static BlueprintCaptureAdapter adapter(
        final String id, final List<String> asked, final CellSource result) {
        return new BlueprintCaptureAdapter() {

            @Override
            public CellSource capture(
                BlueprintHeader header,
                LocalStateSource states,
                LocalTileEntitySource tileEntities) {
                asked.add(id);
                return result;
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public String toString() {
                // 诊断快照与重复注册报错读的是 toString（契约 javadoc 已写明），桩按同口径覆写
                return id;
            }
        };
    }
}
