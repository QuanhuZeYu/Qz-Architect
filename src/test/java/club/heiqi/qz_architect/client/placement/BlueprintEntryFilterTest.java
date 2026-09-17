package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader.Entry;

public class BlueprintEntryFilterTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void sortModesOrderByNameSizeBytesAndTime() throws Exception {
        Path game = temporaryFolder.newFolder("filter-game").toPath();
        write(game, "alpha.qzbp", namedBlueprint("alpha", "Alpha", 2, 2, 2), 1_000L);
        write(game, "beta.qzbp", namedBlueprint("beta", "Beta", 17, 1, 1), 3_000L);
        write(game, "gamma.qzbp", namedBlueprint("gamma", "Gamma", 1, 1, 1), 2_000L);
        List<Entry> entries = new BlueprintFileLoader(game).list().getEntries();
        assertEquals(3, entries.size());

        // 名称升序按显示名（Alpha / Beta / Gamma）。
        assertOrder(BlueprintEntryFilter.apply(entries, "", BlueprintEntryFilter.SORT_NAME),
            "alpha.qzbp", "beta.qzbp", "gamma.qzbp");
        // 尺寸降序：beta 17 格 > alpha 4 格 > gamma 1 格。
        assertOrder(BlueprintEntryFilter.apply(entries, null, BlueprintEntryFilter.SORT_SIZE),
            "beta.qzbp", "alpha.qzbp", "gamma.qzbp");
        // 字节降序：beta 有 2 个 cell，一定最大；alpha / gamma 都是 1 个 cell 且名称等长，按文件名升序兜底。
        assertOrder(BlueprintEntryFilter.apply(entries, "   ", BlueprintEntryFilter.SORT_BYTES),
            "beta.qzbp", "alpha.qzbp", "gamma.qzbp");
        // 时间降序：beta(3000) > gamma(2000) > alpha(1000)。
        assertOrder(BlueprintEntryFilter.apply(entries, "", BlueprintEntryFilter.SORT_TIME),
            "beta.qzbp", "gamma.qzbp", "alpha.qzbp");
    }

    @Test
    public void searchMatchesDisplayNameAndFileNameIgnoringCase() throws Exception {
        Path game = temporaryFolder.newFolder("search-game").toPath();
        write(game, "Captured_House.qzbp", namedBlueprint("house", "我的房子", 2, 2, 2), 0L);
        write(game, "tower.qzbp", namedBlueprint("tower", "Tower", 1, 1, 1), 0L);
        List<Entry> entries = new BlueprintFileLoader(game).list().getEntries();

        assertEquals(2, BlueprintEntryFilter.apply(entries, "", BlueprintEntryFilter.SORT_NAME).size());
        assertEquals(2, BlueprintEntryFilter.apply(entries, "  ", BlueprintEntryFilter.SORT_NAME).size());

        List<Entry> byFileName = BlueprintEntryFilter.apply(entries, "HOUSE", BlueprintEntryFilter.SORT_NAME);
        assertEquals(1, byFileName.size());
        assertEquals("Captured_House.qzbp", byFileName.get(0).getFileName());

        List<Entry> byDisplayName = BlueprintEntryFilter.apply(entries, "房子", BlueprintEntryFilter.SORT_NAME);
        assertEquals(1, byDisplayName.size());
        assertEquals("Captured_House.qzbp", byDisplayName.get(0).getFileName());

        assertTrue(BlueprintEntryFilter.apply(entries, "missing", BlueprintEntryFilter.SORT_NAME).isEmpty());
        // 未知档位回落名称升序：不抛异常、也不原样返回文件系统顺序。名称比较是 Unicode 码点序
        // （不做本地化 collation），因此 "Tower" 排在「我的房子」之前。
        assertOrder(BlueprintEntryFilter.apply(entries, "", 99), "tower.qzbp", "Captured_House.qzbp");
    }

    @Test
    public void searchAlsoMatchesTheGroupName() throws Exception {
        Path game = temporaryFolder.newFolder("group-search-game").toPath();
        Path group = Files.createDirectories(blueprintDirectory(game).resolve("城堡"));
        try (OutputStream output = Files.newOutputStream(group.resolve("tower.qzbp"))) {
            QzbpCodec.write(namedBlueprint("tower", "Tower", 1, 1, 1), output);
        }
        List<Entry> entries = new BlueprintFileLoader(game).list().getEntries();

        assertEquals(1, entries.size());
        assertEquals("城堡", entries.get(0).getGroup());
        // 关键词只出现在分组名里：不搜分组就一份都匹配不到，这正是本条要防住的回归。
        assertEquals(1, BlueprintEntryFilter.apply(entries, "城堡", BlueprintEntryFilter.SORT_NAME).size());
        assertEquals(1, BlueprintEntryFilter.apply(entries, "TOWER", BlueprintEntryFilter.SORT_NAME).size());
        assertTrue(BlueprintEntryFilter.apply(entries, "我的房子", BlueprintEntryFilter.SORT_NAME).isEmpty());
    }

    @Test
    public void sameFileNameInDifferentGroupsIsOrderedByPathNotByEnumeration() throws Exception {
        Path game = temporaryFolder.newFolder("tie-game").toPath();
        Path root = blueprintDirectory(game);
        write(game, "tower.qzbp", namedBlueprint("root-tower", "Tower", 1, 1, 1), 0L);
        writeInto(Files.createDirectories(root.resolve("b-group")), "tower.qzbp",
            namedBlueprint("b-tower", "Tower", 1, 1, 1));
        writeInto(Files.createDirectories(root.resolve("a-group")), "tower.qzbp",
            namedBlueprint("a-tower", "Tower", 1, 1, 1));

        List<Entry> entries = new BlueprintFileLoader(game).list().getEntries();

        // 三份的显示名与文件名完全相同，比较器的兜底键必须落到路径：顺序确定、可预期，不受
        // Files.newDirectoryStream 的枚举顺序影响。按绝对路径升序，分组路径排在根目录同名文件之前。
        assertEquals(3, entries.size());
        List<String> labels = new ArrayList<String>();
        for (Entry entry : entries) {
            labels.add(entry.getLocationLabel());
        }
        assertEquals(
            Arrays.asList("a-group/tower.qzbp", "b-group/tower.qzbp", "tower.qzbp"), labels);
        // 视图侧同一套兜底：过滤排序后的顺序与文件系统列举顺序一致。
        assertEquals(
            labels,
            labelsOf(BlueprintEntryFilter.apply(entries, "", BlueprintEntryFilter.SORT_NAME)));
    }

    private static List<String> labelsOf(List<Entry> entries) {
        List<String> labels = new ArrayList<String>(entries.size());
        for (Entry entry : entries) {
            labels.add(entry.getLocationLabel());
        }
        return labels;
    }

    private static void writeInto(Path directory, String fileName, Blueprint blueprint) throws Exception {
        try (OutputStream output = Files.newOutputStream(directory.resolve(fileName))) {
            QzbpCodec.write(blueprint, output);
        }
    }

    private static Path blueprintDirectory(Path game) {
        return game.resolve("qz_architect").resolve("blueprints");
    }

    private static void assertOrder(List<Entry> entries, String... fileNames) {
        assertEquals(fileNames.length, entries.size());
        for (int index = 0; index < fileNames.length; index++) {
            assertEquals(fileNames[index], entries.get(index).getFileName());
        }
    }

    private static java.nio.file.Path write(
        java.nio.file.Path game, String fileName, Blueprint blueprint, long modifiedMillis) throws Exception {
        java.nio.file.Path directory = game.resolve("qz_architect").resolve("blueprints");
        Files.createDirectories(directory);
        java.nio.file.Path path = directory.resolve(fileName);
        try (OutputStream output = Files.newOutputStream(path)) {
            QzbpCodec.write(blueprint, output);
        }
        if (modifiedMillis > 0L) {
            Files.setLastModifiedTime(path, FileTime.fromMillis(modifiedMillis));
        }
        return path;
    }

    private static Blueprint namedBlueprint(String path, String name, long sizeX, long sizeY, long sizeZ) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:" + path), name, sizeX, sizeY, sizeZ);
        Blueprint.Builder builder = Blueprint.builder(header);
        for (long cell = 0L; cell < header.getCellCount(); cell++) {
            builder.append(emptyCell());
        }
        return builder.build();
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }
}
