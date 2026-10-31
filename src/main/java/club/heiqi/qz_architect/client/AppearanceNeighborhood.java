package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Map;

import club.heiqi.qz_architect.client.appearance.AppearanceSnapshots;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 后台按快照声明的相对格位补充多格主块，访问量受单局部预算约束。 */
final class AppearanceNeighborhood {

    private static final int MAX_EXTRA_CELLS = 4096;

    private AppearanceNeighborhood() {}

    static void extend(ContentRegistry<AppearanceSnapshots.Capability> snapshots, ContentReader reader,
        Map<PreviewPart.Key, ContentRecord> cells, Map<PreviewPart.Key, SemanticValue> data,
        Map<PreviewPart.Key, String> problems, club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent host,
        club.heiqi.qz_architect.core.content.ContentSemantics semantics,
        Map<PreviewPart.Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates)
        throws IOException {
        ArrayDeque<PreviewPart.Key> queue = new ArrayDeque<>(data.keySet());
        int[] reads = { 0 };
        while (!queue.isEmpty()) {
            PreviewPart.Key origin = queue.remove();
            for (SemanticValue dependency : AppearanceSnapshots.dependencies(data.get(origin))) {
                java.util.List<SemanticValue> offset = dependency.list();
                if (offset.size() != 3) throw new IOException("外观依赖不是三维偏移");
                long x = Math.addExact(
                    origin.x,
                    offset.get(0)
                        .bits()),
                    y = Math.addExact(
                        origin.y,
                        offset.get(1)
                            .bits());
                long z = Math.addExact(
                    origin.z,
                    offset.get(2)
                        .bits());
                if (x < 0 || y < 0 || z < 0 || x >= reader.sizeX() || y >= reader.sizeY() || z >= reader.sizeZ())
                    continue;
                PreviewPart.Key key = new PreviewPart.Key(x, y, z);
                if (cells.containsKey(key)) continue;
                if (reads[0] >= MAX_EXTRA_CELLS) {
                    problems.put(origin, "外观多格依赖超过单局部访问预算");
                    continue;
                }
                reads[0]++;
                reader.readCells(x, y, z, x, y, z, (cx, cy, cz, content) -> {
                    ContentRecord local = ContentRecord.COMPOSITE.equals(content.ref.partition)
                        ? PreviewPlanner.resolve(reader, content, cx, cy, cz)
                        : content;
                    contentStates.put(
                        key,
                        club.heiqi.qz_architect.core.construction.ConstructionTargets.interpret(
                            reader,
                            cx,
                            cy,
                            cz,
                            local,
                            semantics,
                            club.heiqi.qz_architect.core.space.SpatialTransform.identity(1, 1, 1)));
                    try {
                        SemanticValue visual = AppearanceSnapshots
                            .snapshot(snapshots, reader, cx, cy, cz, local, host, contentStates.get(key));
                        if (visual != null) {
                            data.put(key, visual);
                            queue.add(key);
                        }
                    } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap error) {
                        if (!ContentRecord.ENTRY.equals(local.ref.partition)) {
                            problems.put(key, "来源外观依赖数据无法解码：" + error.getMessage());
                            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                                .warn("预览依赖外观解码失败 cell=" + key + " contract=" + local.contract, error);
                        }
                    }
                    cells.put(key, PreviewPlanner.appearanceRecord(local));
                });
            }
        }
    }
}
