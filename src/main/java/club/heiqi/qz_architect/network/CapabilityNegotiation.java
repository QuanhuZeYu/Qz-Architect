package club.heiqi.qz_architect.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;

/** 能力协商：两端声明取交集，缺失与不匹配必须显式拒绝并保留诊断，不得静默降级。 */
public final class CapabilityNegotiation {
    public enum Kind { MATCHED, PARTIAL, REJECTED }

    public static final class Result {
        private final Kind kind;
        private final CapabilityManifest agreed;
        private final List<String> rejections;

        private Result(Kind kind, CapabilityManifest agreed, List<String> rejections) {
            this.kind = kind;
            this.agreed = Objects.requireNonNull(agreed, "agreed");
            this.rejections = Collections.unmodifiableList(new ArrayList<String>(rejections));
        }

        public Kind kind() { return kind; }
        public CapabilityManifest agreed() { return agreed; }
        public List<String> rejections() { return rejections; }
        /** 只有 MATCHED/PARTIAL 可继续；拒绝态不得被当作可用。 */
        public boolean isUsable() { return kind != Kind.REJECTED; }
    }

    public static Result negotiate(CapabilityManifest client, CapabilityManifest server) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(server, "server");
        List<String> rejections = new ArrayList<String>();
        if (!server.supportsProtocol(client.formatVersion())) {
            rejections.add("协议版本不匹配：客户端 " + client.formatVersion() + "，服务端 " + server.formatVersion());
            return new Result(Kind.REJECTED, empty(server), rejections);
        }
        if (client.contractVersion() == null || server.contractVersion() == null
            || !client.contractVersion().equals(server.contractVersion())) {
            rejections.add("契约版本不匹配：客户端 " + client.contractVersion() + "，服务端 " + server.contractVersion());
            return new Result(Kind.REJECTED, empty(server), rejections);
        }
        Map<ContentId, Set<ContentId>> agreed = new LinkedHashMap<ContentId, Set<ContentId>>();
        for (Map.Entry<ContentId, Set<ContentId>> entry : client.contents().entrySet()) {
            ContentId content = entry.getKey();
            Set<ContentId> serverKinds = server.contents().get(content);
            if (serverKinds == null) {
                rejections.add("服务端不支持内容：" + content);
                continue;
            }
            Set<ContentId> shared = new LinkedHashSet<ContentId>();
            for (ContentId kind : entry.getValue()) {
                if (serverKinds.contains(kind)) shared.add(kind);
                else rejections.add("服务端不支持能力种类：" + content + "/" + kind);
            }
            if (!shared.isEmpty()) agreed.put(content, shared);
        }
        CapabilityManifest negotiated = CapabilityManifest.of(client.formatVersion(), client.contractVersion(),
            server.rulesGeneration(), server.environment(), agreed);
        if (agreed.isEmpty()) return new Result(Kind.REJECTED, negotiated, rejections);
        return new Result(rejections.isEmpty() ? Kind.MATCHED : Kind.PARTIAL, negotiated, rejections);
    }

    private static CapabilityManifest empty(CapabilityManifest server) {
        return CapabilityManifest.of(server.formatVersion(), server.contractVersion(), server.rulesGeneration(),
            server.environment(), Collections.<ContentId, Set<ContentId>>emptyMap());
    }
}
