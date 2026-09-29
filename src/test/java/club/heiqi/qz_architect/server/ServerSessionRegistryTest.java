package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport;
import club.heiqi.qz_architect.network.CapabilityManifest;
import club.heiqi.qz_architect.network.ConnectionEpoch;

/**
 * 服务端每玩家会话：能力声明是创建投影的前置条件，会话绑定登录的玩家实例，登出即作废。
 *
 * <p>协商本身的判据由 {@code CapabilityNegotiationTest} 负责；这里只钉住"服务端受理面"——
 * 缺失与被拒的声明都不能放行，旧连接（旧玩家实例）排队的帧不能复活会话、也不能在新会话里执行。</p>
 */
public class ServerSessionRegistryTest {

    private ContentRulesTestSupport rules;
    private final ServerSessionRegistry registry = ServerSessionRegistry.getInstance();

    @Before
    public void publishRules() throws Exception {
        rules = new ContentRulesTestSupport();
        rules.publish();
        registry.clear();
    }

    @After
    public void restoreRules() {
        registry.clear();
        rules.close();
    }

    /**
     * 客户端一侧：以另一份独立装配的同一注册声明（生产路径下两端各自装配、各自冻结）。
     * 单测环境没有原版方块注册表，只能装配宿主贡献者；它仍钉住"两端独立装配必须协商通过"，
     * 防止端侧差异注册或不确定的契约串让正常配置下的创建全部被误拒。
     */
    private static CapabilityManifest sameBuild() {
        return CapabilityManifest.serverCapabilities(EnvironmentManifest.unknown(),
            ContentRulesTestSupport.rules().snapshot());
    }

    private static CapabilityManifest otherContract() {
        Map<ContentId, Set<ContentId>> contents = new LinkedHashMap<ContentId, Set<ContentId>>();
        contents.put(ContentId.parse("minecraft:stone"), Collections.singleton(ContentId.parse("qz_architect:resolve")));
        return CapabilityManifest.of(0, "another-build", 3L, EnvironmentManifest.unknown(), contents);
    }

    @Test
    public void missingAndRejectedDeclarationsAreRefused() {
        UUID player = UUID.randomUUID();
        Object owner = new Object();
        registry.begin(player, owner);
        assertNotNull("未声明能力的客户端不得创建投影", registry.refusal(player));

        registry.declare(player, otherContract());
        assertNotNull("被拒绝的声明不得降级成放行", registry.refusal(player));

        registry.declare(player, sameBuild());
        assertNull(registry.refusal(player));
    }

    @Test
    public void loggingOutRetiresTheSessionEpochAndItsDeclaration() {
        UUID player = UUID.randomUUID();
        Object first = new Object();
        registry.begin(player, first);
        ConnectionEpoch previous = registry.epochOf(player, first);
        registry.declare(player, sameBuild());
        assertTrue(registry.isCurrent(player, previous));

        registry.end(player, first);

        assertFalse("登出前排队的任务不得在之后执行", registry.isCurrent(player, previous));
        Object second = new Object();
        registry.begin(player, second);
        ConnectionEpoch next = registry.epochOf(player, second);
        assertNotEquals("重新登录必须是新的连接代，而不是从同一个值重新计数", previous, next);
        assertFalse(registry.isCurrent(player, previous));
        assertNotNull("上一会话的声明不得延续到新会话", registry.refusal(player));
    }

    /** 旧连接在登出之后才读到的帧：它懒建的会话不能被重新登录的新连接沿用。 */
    @Test
    public void aLateFrameOfTheOldConnectionCannotLeakIntoTheNextLogin() {
        UUID player = UUID.randomUUID();
        Object old = new Object();
        registry.begin(player, old);
        registry.end(player, old);
        ConnectionEpoch stale = registry.epochOf(player, old);

        Object fresh = new Object();
        registry.begin(player, fresh);

        assertFalse("旧连接的排队任务不得在新会话里执行", registry.isCurrent(player, stale));
        assertNull("旧玩家实例不再有当前代", registry.epochOf(player, old));
        assertNotNull(registry.epochOf(player, fresh));
    }

    /** 顶号：旧实例的登出事件可能晚于新实例登录，不能作废新会话。 */
    @Test
    public void aLateLogoutOfTheReplacedInstanceKeepsTheNewSession() {
        UUID player = UUID.randomUUID();
        Object old = new Object();
        registry.begin(player, old);
        Object fresh = new Object();
        registry.begin(player, fresh);
        ConnectionEpoch current = registry.epochOf(player, fresh);
        registry.declare(player, sameBuild());

        registry.end(player, old);

        assertTrue(registry.isCurrent(player, current));
        assertNull(registry.refusal(player));
    }

    /** 首帧先于登录事件到达时懒建的会话，登录事件不得把已收到的声明冲掉。 */
    @Test
    public void aLoginEventAfterTheFirstFrameKeepsTheDeclaration() {
        UUID player = UUID.randomUUID();
        Object owner = new Object();
        ConnectionEpoch early = registry.epochOf(player, owner);
        registry.declare(player, sameBuild());

        registry.begin(player, owner);

        assertTrue(registry.isCurrent(player, early));
        assertNull(registry.refusal(player));
    }
}
