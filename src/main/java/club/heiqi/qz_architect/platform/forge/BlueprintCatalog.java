package club.heiqi.qz_architect.platform.forge;

import club.heiqi.qz_architect.core.library.BlueprintSummary;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.LibraryPage;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 蓝图库的目录检索与分页；仅由宿主的文件工作者调用。 */
final class BlueprintCatalog {
    private final Path cards;
    private final BlueprintLibrary library;
    private final BooleanSupplier active;

    BlueprintCatalog(Path cards, BlueprintLibrary library, BooleanSupplier active) {
        this.cards = cards;
        this.library = library;
        this.active = active;
    }

    LibraryPage readPage(String query, UUID cursor) throws IOException {
        List<UUID> ids = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(cards, "*.png")) {
            for (Path file : entries) {
                String name = file.getFileName().toString();
                UUID id;
                try { id = UUID.fromString(name.substring(0, name.length() - 4)); }
                catch (IllegalArgumentException e) { continue; }
                if (name.equals(id + ".png") && (cursor == null || id.compareTo(cursor) > 0)) ids.add(id);
            }
        }
        Collections.sort(ids);
        List<BlueprintSummary> selected = new ArrayList<>();
        for (UUID id : ids) {
            if (!active.getAsBoolean()) throw new IOException("单人会话已关闭");
            BlueprintSummary summary;
            try {
                summary = PngCardReader.summary(library.file(id));
                if (!summary.identity.id.equals(id)) throw new IOException("文件名与蓝图 UUID 不一致");
            } catch (IOException | RuntimeException e) { throw new IOException("卡片读取失败：" + id, e); }
            if (!query.isEmpty() && !summary.name.toLowerCase(Locale.ROOT).contains(query)
                && !id.toString().contains(query)) continue;
            // 按查询命中项分页，游标停在本页最后一个匹配项。
            if (selected.size() == 32) return new LibraryPage(selected, selected.get(31).identity.id);
            selected.add(summary);
        }
        return new LibraryPage(selected, null);
    }
}
