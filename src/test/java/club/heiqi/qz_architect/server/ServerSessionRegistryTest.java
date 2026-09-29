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

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.network.CapabilityManifest;
import club.heiqi.qz_architect.network.CapabilityNegotiation;
import club.heiqi.qz_architect.network.ConnectionEpoch;

/**
 * 服务端每玩家会话：能力声明是创建投影的前置条件，登出即作废声明与连接代。
 *
 * <p>协商本身的判据由 {@code CapabilityNegotiationTest} 负责；这里只钉住"服务端受理面"——
 * 缺失声明与被拒声明都不能放行且必须说明原因，旧会话的连接代在登出后不再是当前代。</p>
 */
public class ServerSessionRegistryTest {

    private static final ContentId STONE = ContentId.parse("minecraft:stone");
    private static final ContentId RESOLVE = ContentId.parse("qz_architect:resolve");

    private static CapabilityManifest manifest(String contract) {
        Map<ContentId, Set<ContentId>> contents = new LinkedHashMap<ContentId, Set<ContentId>>();
        contents.put(STONE, Collections.singleton(RESOLVE));
        return CapabilityManifest.of(0, contract, 3L, EnvironmentManifest.unknown(), contents);
    }

    private final ServerSessionRegistry registry = new ServerSessionRegistry(() -> manifest("1.7.10-1"));

    @Test
    public void missingDeclarationIsRefusedWithDiagnostic() {
        UUID player = UUID.randomUUID();
        registry.epochOf(player);

        String refusal = registry.refusal(player);
        assertNotNull("未声明能力的客户端不得创建投影", refusal);
        assertTrue("拒绝必须说明是能力声明缺失: " + refusal, refusal.contains("能力声明"));
    }

    @Test
    public void rejectedDeclarationIsRefusedAndKeepsNegotiationDiagnostic() {
        UUID player = UUID.randomUUID();
        CapabilityNegotiation.Result result = registry.declare(player, manifest("1.7.10-2"));

        assertFalse(result.isUsable());
        String refusal = registry.refusal(player);
        assertNotNull("被拒绝的声明不得降级成放行", refusal);
        assertTrue("拒绝必须保留协商诊断: " + refusal, refusal.contains("契约版本"));
    }

    @Test
    public void usableDeclarationIsAdmitted() {
        UUID player = UUID.randomUUID();
        registry.declare(player, manifest("1.7.10-1"));

        assertNull(registry.refusal(player));
    }

    @Test
    public void loggingOutRetiresTheSessionEpochAndItsDeclaration() {
        UUID player = UUID.randomUUID();
        ConnectionEpoch previous = registry.epochOf(player);
        registry.declare(player, manifest("1.7.10-1"));
        assertTrue(registry.isCurrent(player, previous));

        registry.end(player);

        assertFalse("登出前排队的任务不得在之后执行", registry.isCurrent(player, previous));
        ConnectionEpoch next = registry.epochOf(player);
        assertNotEquals("重新登录必须是新的连接代，而不是从同一个值重新计数", previous, next);
        assertFalse(registry.isCurrent(player, previous));
        assertNotNull("上一会话的声明不得延续到新会话", registry.refusal(player));
    }

    @Test
    public void sessionsOfDifferentPlayersAreIndependent() {
        UUID leaving = UUID.randomUUID();
        UUID staying = UUID.randomUUID();
        registry.epochOf(leaving);
        ConnectionEpoch stayingEpoch = registry.epochOf(staying);
        registry.declare(staying, manifest("1.7.10-1"));

        registry.end(leaving);

        assertTrue("另一个玩家登出不得作废本玩家的会话", registry.isCurrent(staying, stayingEpoch));
        assertNull(registry.refusal(staying));
    }
}
