package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;

/** 固定总需只映射当前有界页供原卡片浏览；参考量不取得补料资格。 */
final class MaterialReferenceQuery {

    private MaterialReferenceQuery() {}

    static SingleplayerSession.Query open(SingleplayerSession session, UUID instance, String query, String cursor,
        Tracking tracking, Consumer<SingleplayerSession.Outcome<MaterialPreparation.Page>> reply) {
        return session.materialDemand(instance, query, cursor, outcome -> {
            if (!outcome.success()) { reply.accept(SingleplayerSession.Outcome.failed(outcome.error)); return; }
            MaterialDemand.Page page = outcome.value;
            ArrayList<MaterialPreparation.Item> rows = new ArrayList<>();
            for (MaterialDemand.Row row : page.rows)
                rows.add(new MaterialPreparation.Item(row, row.key(), 0, 0, page.complete));
            reply.accept(SingleplayerSession.Outcome.ok(new MaterialPreparation.Page(rows, 0, page.unresolved, true,
                page.nextCursor, page.complete, page.revision, page.processedCells, page.totalCells, page.processedExtras,
                page.totalExtras, page.processedMergeRows, tracking, false, 0, 0, 0, 0)));
        });
    }
}
