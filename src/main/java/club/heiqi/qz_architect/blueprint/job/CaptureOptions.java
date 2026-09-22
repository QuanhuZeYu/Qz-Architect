package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/**
 * 采集选项：产出档案的登记身份（唯一编码与显示名）。
 * 语义口径（规则快照、编码限额等）来自绑定上下文与既有配置，不由请求自报。
 */
public final class CaptureOptions {
    private final ContentId blueprintId;
    private final String blueprintName;

    public CaptureOptions(ContentId blueprintId, String blueprintName) {
        this.blueprintId = Objects.requireNonNull(blueprintId, "blueprintId");
        this.blueprintName = Objects.requireNonNull(blueprintName, "blueprintName");
    }

    public ContentId blueprintId() { return blueprintId; }
    public String blueprintName() { return blueprintName; }
}
