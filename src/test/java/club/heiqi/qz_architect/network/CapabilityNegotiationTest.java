package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import org.junit.Test;

/** 能力协商必须显式拒绝不匹配与缺失，不得把拒绝降级成可用。 */
public class CapabilityNegotiationTest {
    private static final ContentId RESOLVE = ContentId.parse("qz_architect:capability/resolve");
    private static final ContentId TRANSFORM = ContentId.parse("qz_architect:capability/transform");
    private static final ContentId STONE = ContentId.parse("minecraft:stone");
    private static final ContentId WOOD = ContentId.parse("minecraft:wood");

    private static CapabilityManifest manifest(int protocol, String contract, ContentId content, ContentId... kinds) {
        Map<ContentId, Set<ContentId>> contents = new LinkedHashMap<ContentId, Set<ContentId>>();
        Set<ContentId> declared = new LinkedHashSet<ContentId>();
        for (ContentId kind : kinds) declared.add(kind);
        contents.put(content, declared);
        return CapabilityManifest.of(protocol, contract, 7L, EnvironmentManifest.unknown(), contents);
    }

    @Test public void matchingCapabilitiesNegotiateCompletely() {
        CapabilityManifest client = manifest(0, "1.7.10-1", STONE, RESOLVE, TRANSFORM);
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(client, manifest(0, "1.7.10-1", STONE, RESOLVE, TRANSFORM));

        assertEquals(CapabilityNegotiation.Kind.MATCHED, result.kind());
        assertTrue(result.rejections().isEmpty());
        assertTrue(result.isUsable());
        assertTrue(result.agreed().supportsCapability(STONE, TRANSFORM));
    }

    @Test public void protocolVersionMismatchIsRejectedInsteadOfDowngraded() {
        CapabilityManifest client = manifest(0, "1.7.10-1", STONE, RESOLVE);
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(client, manifest(1, "1.7.10-1", STONE, RESOLVE));

        assertEquals(CapabilityNegotiation.Kind.REJECTED, result.kind());
        assertFalse(result.isUsable());
        assertFalse(result.rejections().isEmpty());
        assertTrue("拒绝必须说明是协议版本问题: " + result.rejections(), result.rejections().get(0).contains("协议版本"));
    }

    @Test public void missingCapabilityKindStaysPartialAndKeepsAgreedSubset() {
        CapabilityManifest client = manifest(0, "1.7.10-1", STONE, RESOLVE, TRANSFORM);
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(client, manifest(0, "1.7.10-1", STONE, RESOLVE));

        assertEquals(CapabilityNegotiation.Kind.PARTIAL, result.kind());
        assertTrue(result.isUsable());
        assertTrue(result.agreed().supportsCapability(STONE, RESOLVE));
        assertFalse("未声明的能力种类不得出现在交集里", result.agreed().supportsCapability(STONE, TRANSFORM));
        assertFalse(result.rejections().isEmpty());
    }

    @Test public void nothingSharedWithTheServerIsRejected() {
        CapabilityManifest client = manifest(0, "1.7.10-1", WOOD, RESOLVE);
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(client, manifest(0, "1.7.10-1", STONE, RESOLVE));

        assertEquals(CapabilityNegotiation.Kind.REJECTED, result.kind());
        assertTrue("没有可共享内容时交集必须为空: " + result.agreed().contents(), result.agreed().contents().isEmpty());
        assertFalse(result.isUsable());
    }
}
