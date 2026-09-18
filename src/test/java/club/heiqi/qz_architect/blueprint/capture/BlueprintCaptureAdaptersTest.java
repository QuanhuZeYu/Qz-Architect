package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 创建扩展点的链语义：<b>按注册顺序询问、第一个返回非 null 的胜出、就短不再问</b>。
 *
 * <p>为什么这几条值得测：内置原版实现靠「{@code loadComplete} 最后注册」取得兜底位置，
 * 「第三方可接管」完全是顺序的产物——顺序一旦被改动（例如有人把内置提到最前），第三方注册了也永远
 * 轮不到，而那种退化在日常使用里表现为「我的插件没生效」，很难归因。这里把顺序与短路钉住。</p>
 *
 * <p><b>本类会向进程级注册表添加常驻条目</b>（该注册表没有 unregister 通道），因此断言不依赖
 * 「链是空的」：只断言新注册者在链上的相对顺序。另有一处如实登记——「链全空时返回 null」这条分支
 * 在进程内注册之后不可复现（内置贡献者注册后它也不会再发生），故不单独断言。</p>
 */
public class BlueprintCaptureAdaptersTest {

    /** 桩来源：只用来断言「哪个适配器的返回值胜出」，不参与真实读取。 */
    private static final QzbpBinaryCodec.CubicCellSource SOURCE = new QzbpBinaryCodec.CubicCellSource() {

        @Override
        public CubicCell get(long cellIndex) {
            return null;
        }
    };

    @Test
    public void asksInRegistrationOrderAndStopsAtTheFirstNonNull() throws IOException {
        final List<String> asked = new ArrayList<String>();
        BlueprintCaptureAdapters.register(adapter("test:third_party", asked, null));
        BlueprintCaptureAdapters.register(adapter("test:builtin", asked, SOURCE));

        QzbpBinaryCodec.CubicCellSource result = BlueprintCaptureAdapters.capture(null, null, null);

        assertEquals("必须按注册顺序询问：先第三方、后内置", Arrays.asList("test:third_party", "test:builtin"), asked);
        assertSame("第一个返回非 null 的适配器胜出", SOURCE, result);

        // 短路：再加一个「总是接管」的适配器，它排在后面，因此这一次也不该被问到
        asked.clear();
        BlueprintCaptureAdapters.register(adapter("test:greedy", asked, SOURCE));
        assertSame("已有人接管时结果不变", SOURCE, BlueprintCaptureAdapters.capture(null, null, null));
        assertEquals("已有人接管后不得继续问后面的适配器",
            Arrays.asList("test:third_party", "test:builtin"), asked);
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

    /** 记录被问过的 id；{@code result} 为 null 表示「不接管」。 */
    private static BlueprintCaptureAdapter adapter(
        final String id, final List<String> asked, final QzbpBinaryCodec.CubicCellSource result) {
        return new BlueprintCaptureAdapter() {

            @Override
            public QzbpBinaryCodec.CubicCellSource capture(
                BlueprintHeader header,
                DenseBlueprintCellSource.LocalStateSource states,
                DenseBlueprintCellSource.LocalTileEntitySource tileEntities) {
                asked.add(id);
                return result;
            }

            @Override
            public String id() {
                return id;
            }
        };
    }
}
