package club.heiqi.qz_architect.blueprint.ghost;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/**
 * 幽灵模型扩展点的注册式实现：按 ID 命中优先、兜底逐个尝试、优先级接管、同优先级 fail-fast。
 *
 * <p>用假解析器（只记调用、不真画几何）覆盖"谁被问到、按什么顺序"，与真实渲染无关。</p>
 */
public class GhostModelResolversTest {

    private static BlueprintState state(String type) {
        return BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse(type), new ContentId[0], new StateValue[0]);
    }

    @Test
    public void indexedContributorWinsAndFallbackIsOnlyAskedWhenNobodyIndexedIt() {
        GhostModelResolvers resolvers = new GhostModelResolvers();
        Recording fallback = new Recording(false);
        Recording indexed = new Recording(true);
        resolvers.register(Collections.singletonList("mod:lamp"), indexed);
        resolvers.registerFallback(fallback);

        assertTrue("索引命中者必须被问到并生效",
            resolvers.append(context("mod:lamp"), GhostMesh.builder()));
        assertFalse("兜底不得被越级询问", fallback.asked);

        assertFalse("无人接管时兜底被问到，但它也拒绝 → 未适配",
            resolvers.append(context("mod:unknown"), GhostMesh.builder()));
        assertTrue(fallback.asked);
        assertTrue("索引命中者不该被问第二次", indexed.askedOnce);
    }

    @Test
    public void fallbacksAreAskedInOrderUntilOneAccepts() {
        GhostModelResolvers resolvers = new GhostModelResolvers();
        Recording first = new Recording(false);
        Recording second = new Recording(true);
        resolvers.registerFallback(first);
        resolvers.registerFallback(second);

        assertTrue("第一个兜底拒绝后必须继续问第二个",
            resolvers.append(context("mod:unknown"), GhostMesh.builder()));
        assertTrue(first.asked);
        assertTrue(second.asked);
    }

    @Test
    public void higherPriorityOverridesAnAlreadyClaimedContentId() {
        GhostModelResolvers resolvers = new GhostModelResolvers();
        resolvers.register(Collections.singletonList("minecraft:chest"), new Recording(false));
        Recording override = new Recording(true);
        resolvers.register(Collections.singletonList("minecraft:chest"), override, 100);

        assertTrue("高优先级必须接管已被内置实现占用的 ID",
            resolvers.append(context("minecraft:chest"), GhostMesh.builder()));
        assertTrue(override.asked);
        assertTrue("诊断快照要同时看得见被覆盖者与接管者：" + resolvers.describe(),
            resolvers.describe().get("minecraft:chest").contains("priority 100"));
    }

    @Test
    public void samePriorityOnTheSameContentIdFailsFast() {
        GhostModelResolvers resolvers = new GhostModelResolvers();
        resolvers.register(Collections.singletonList("mod:a"), new Recording(true), 5);

        assertThrows(IllegalStateException.class,
            () -> resolvers.register(Collections.singletonList("mod:a"), new Recording(true), 5));
    }

    @Test
    public void freezeClosesTheRegistrationWindow() {
        GhostModelResolvers resolvers = new GhostModelResolvers();
        resolvers.freeze();
        resolvers.freeze();

        assertTrue(resolvers.isFrozen());
        assertThrows(IllegalStateException.class,
            () -> resolvers.register(Collections.singletonList("mod:late"), new Recording(true)));
        assertThrows(IllegalStateException.class, () -> resolvers.registerFallback(new Recording(true)));
    }

    private static GhostModelContext context(String type) {
        return new GhostModelContext(new EmptyStates(), state(type), 0L, 0L, 0L);
    }

    /** 只记调用、按构造时的答案返回。 */
    private static final class Recording implements GhostModelResolver {

        private final boolean accepts;
        private boolean asked;
        private boolean askedOnce = true;

        private Recording(boolean accepts) {
            this.accepts = accepts;
        }

        @Override
        public boolean append(GhostModelContext context, GhostMesh.Builder output) {
            if (asked) {
                askedOnce = false;
            }
            asked = true;
            return accepts;
        }
    }

    private static final class EmptyStates implements GhostStateView {

        @Override
        public club.heiqi.qz_architect.blueprint.model.BlueprintContent content(long localX, long localY, long localZ) {
            return new club.heiqi.qz_architect.blueprint.model.BlueprintContent(BlueprintState.empty(),
                new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
        }
    }
}
