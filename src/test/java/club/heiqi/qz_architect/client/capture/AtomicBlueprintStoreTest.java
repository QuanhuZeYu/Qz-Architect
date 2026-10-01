package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;

public class AtomicBlueprintStoreTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void successfulSaveProducesOneReadableFinalFile() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        BlueprintHeader header = header();
        CubicCell cell = emptyCell();

        Path saved = store.save(header, index -> cell, "capture-test");

        assertEquals(store.getDirectory().resolve("capture-test.qzbp"), saved);
        assertTrue(Files.isRegularFile(saved));
        assertEquals(1, countEntries(store.getDirectory(), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
        try (java.io.InputStream input = Files.newInputStream(saved)) {
            Blueprint decoded = QzbpCodec.read(input, BlueprintDecodePolicy.permissive());
            assertEquals(header, decoded.getHeader());
            assertEquals(cell, decoded.getCell(0));
        }
    }

    @Test
    public void existingFinalFileIsNeverOverwritten() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("existing-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        Path existing = store.save(header(), index -> emptyCell(), "capture-existing");
        byte[] original = Files.readAllBytes(existing);

        assertThrows(
            FileAlreadyExistsException.class,
            () -> store.save(header(), index -> emptyCell(), "capture-existing"));

        assertArrayEquals(original, Files.readAllBytes(existing));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void exactServerBytesAreSavedWithoutReencoding() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("server-bytes-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        QzbpCodec.write(Blueprint.builder(header()).append(emptyCell()).build(), output);
        byte[] qzbp = output.toByteArray();

        Path saved = store.saveBytes(qzbp, "capture-server");

        assertArrayEquals(qzbp, Files.readAllBytes(saved));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void sourceFailureLeavesNoFinalOrTemporaryFile() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("failed-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        IOException failure = new IOException("source failed");

        IOException actual = assertThrows(
            IOException.class,
            () -> store.save(header(), index -> {
                throw failure;
            }, "capture-failed"));

        assertSame(failure, actual);
        assertFalse(Files.exists(store.getDirectory().resolve("capture-failed.qzbp")));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void unsafeFileStemIsRejectedBeforeCreatingDirectory() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("unsafe-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);

        assertThrows(
            IllegalArgumentException.class,
            () -> store.save(header(), index -> emptyCell(), "../outside"));
        assertFalse(Files.exists(store.getDirectory()));
    }

    @Test
    public void renamePreservesTheCapturedSourceManifest() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("rename-source-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        SourceManifest source = capturedSource();
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("qz_architect:capture/test"), "Capture",
            1, 1, 1, 0, 0, 0, source);
        Path saved = store.save(header, index -> emptyCell(), "capture-source");

        store.rename(saved, "新名字");

        try (java.io.InputStream input = Files.newInputStream(saved)) {
            Blueprint decoded = QzbpCodec.read(input, BlueprintDecodePolicy.permissive());
            assertEquals("重命名不得把来源代降级为 unknown", source, decoded.getSource());
            assertEquals(41L, decoded.getSource().captureGeneration());
        }
    }

    private static SourceManifest capturedSource() {
        return new SourceManifest(SourceManifest.CaptureOrigin.CLIENT, EnvironmentManifest.unknown(),
            Collections.<SourceManifest.AdapterUse>emptyList(), 41L);
    }

    @Test
    public void renameRewritesOnlyTheDisplayNameInPlace() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("rename-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        Path saved = store.save(header(), index -> emptyCell(), "capture-rename");

        Path renamed = store.rename(saved, "  新名字 ");

        assertEquals(saved, renamed);
        assertTrue(Files.isRegularFile(saved));
        assertEquals(1, countEntries(store.getDirectory(), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
        try (java.io.InputStream input = Files.newInputStream(saved)) {
            Blueprint decoded = QzbpCodec.read(input, BlueprintDecodePolicy.permissive());
            assertEquals("新名字", decoded.getHeader().getName());
            assertEquals(header().getId(), decoded.getHeader().getId());
            assertEquals(1L, decoded.getHeader().getSizeX());
            assertEquals(1L, decoded.getHeader().getSizeY());
            assertEquals(1L, decoded.getHeader().getSizeZ());
            assertEquals(emptyCell(), decoded.getCell(0));
        }
    }

    @Test
    public void renamePreservesEveryCellAcrossReencoding() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("rename-cells-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        // 尺寸是世界方块数，派生 cell 数按 CubicCell.EDGE=16 向上取整：sizeX=17 -> (17-1)/16+1 = 2 个 cell。
        // 只有 sizeX >= 17 才走得到“多个 cell 重编码不丢 cell”的路径（sizeX=2 仍是 1 个 cell）。
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("qz_architect:capture/cells"), "Capture", 17, 1, 1);
        Path saved = store.save(header, index -> emptyCell(), "capture-rename-cells");

        store.rename(saved, "改名后的蓝图");

        try (java.io.InputStream input = Files.newInputStream(saved)) {
            Blueprint decoded = QzbpCodec.read(input, BlueprintDecodePolicy.permissive());
            assertEquals("改名后的蓝图", decoded.getHeader().getName());
            assertEquals(2L, decoded.getHeader().getCellCount());
            assertEquals(emptyCell(), decoded.getCell(0));
            assertEquals(emptyCell(), decoded.getCell(1));
        }
    }

    @Test
    public void renameRejectsInvalidNamesBeforeTouchingTheFile() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("rename-invalid-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        Path saved = store.save(header(), index -> emptyCell(), "capture-rename-invalid");
        byte[] original = Files.readAllBytes(saved);

        assertThrows(IllegalArgumentException.class, () -> store.rename(saved, "   "));
        assertThrows(IllegalArgumentException.class, () -> store.rename(saved, "a\nb"));
        assertThrows(IllegalArgumentException.class, () -> store.rename(saved, repeated('a', 65)));
        assertArrayEquals(original, Files.readAllBytes(saved));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void renameMissingOrOutsideFileIsRejected() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("rename-missing-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        assertThrows(
            NoSuchFileException.class,
            () -> store.rename(store.getDirectory().resolve("missing.qzbp"), "New Name"));

        File otherDirectory = temporaryFolder.newFolder("rename-other-game");
        Path outside = otherDirectory.toPath().resolve("capture-outside.qzbp");
        assertThrows(IllegalArgumentException.class, () -> store.rename(outside, "New Name"));
    }

    @Test
    public void deleteRemovesTheFinalFileAndLeavesNoTemporaryFile() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("delete-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        Path saved = store.save(header(), index -> emptyCell(), "capture-delete");

        store.delete(saved);

        assertFalse(Files.exists(saved));
        assertEquals(0, countEntries(store.getDirectory(), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void deleteMissingOrOutsideFileIsRejected() throws Exception {
        File gameDirectory = temporaryFolder.newFolder("delete-missing-game");
        AtomicBlueprintStore store = new AtomicBlueprintStore(gameDirectory);
        assertThrows(
            NoSuchFileException.class,
            () -> store.delete(store.getDirectory().resolve("missing.qzbp")));

        File otherDirectory = temporaryFolder.newFolder("delete-other-game");
        Path outside = otherDirectory.toPath().resolve("capture-outside.qzbp");
        Files.write(outside, new byte[] { 1 });
        assertThrows(IllegalArgumentException.class, () -> store.delete(outside));
        assertTrue(Files.exists(outside));
    }

    @Test
    public void deleteAllRemovesEveryTargetAndReportsCompletion() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("batch-game"));
        Path first = store.save(header(), index -> emptyCell(), "batch-a");
        Path second = store.save(header(), index -> emptyCell(), "batch-b");
        Path third = store.save(header(), index -> emptyCell(), "batch-c");

        AtomicBlueprintStore.DeletionReport report = store.deleteAll(Arrays.asList(first, second, third));

        assertTrue(report.isComplete());
        assertEquals(3, report.getDeletedCount());
        assertEquals(0, report.getFailedCount());
        assertEquals(null, report.getFirstFailure());
        assertEquals(0, countEntries(store.getDirectory(), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void deleteAllKeepsGoingAndReportsPartialFailure() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("partial-game"));
        Path kept = store.save(header(), index -> emptyCell(), "partial-a");
        Path missing = store.getDirectory().resolve("partial-missing.qzbp");
        Path outside = temporaryFolder.newFile("outside.qzbp").toPath();

        AtomicBlueprintStore.DeletionReport report = store.deleteAll(Arrays.asList(kept, missing, outside));

        // 一份失败不中止：能删的照删，失败份数与首个失败原因如实回报，界面上不会说成「删除完成」。
        assertFalse(report.isComplete());
        assertEquals(1, report.getDeletedCount());
        assertEquals(2, report.getFailedCount());
        assertTrue(report.getFirstFailure() != null && !report.getFirstFailure().isEmpty());
        assertFalse(Files.exists(kept));
        assertTrue(Files.exists(outside));
    }

    @Test
    public void duplicateCopiesBytesAndNeverOverwrites() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("copy-game"));
        Path source = store.save(header(), index -> emptyCell(), "copy-source");
        byte[] original = Files.readAllBytes(source);

        Path first = store.duplicate(source);
        Path second = store.duplicate(source);

        // 字节等价（不重编码）、来源不变、文件名唯一并顺延，绝不覆盖已有文件。
        assertEquals("copy-source-copy.qzbp", first.getFileName().toString());
        assertEquals("copy-source-copy-2.qzbp", second.getFileName().toString());
        assertArrayEquals(original, Files.readAllBytes(first));
        assertArrayEquals(original, Files.readAllBytes(second));
        assertArrayEquals(original, Files.readAllBytes(source));
        // 以复制品为来源时词干继续顺延（copy-copy），不会与原件命名空间冲突。
        Path third = store.duplicate(first);
        assertEquals("copy-source-copy-copy.qzbp", third.getFileName().toString());
        assertArrayEquals(original, Files.readAllBytes(third));

        assertEquals(4, countEntries(store.getDirectory(), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void duplicateRejectsMissingOrOutsideSource() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("copy-guard-game"));
        store.save(header(), index -> emptyCell(), "copy-guard");
        Path outside = temporaryFolder.newFile("outside-copy.qzbp").toPath();

        assertThrows(NoSuchFileException.class,
            () -> store.duplicate(store.getDirectory().resolve("missing.qzbp")));
        assertThrows(IllegalArgumentException.class, () -> store.duplicate(outside));
        // 目录外的文件必须原封不动。
        assertTrue(Files.exists(outside));
    }

    @Test
    public void groupFilesStayEditableAndDuplicatesStayInTheirOwnGroup() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("group-game"));
        // 蓝图目录由 store 在使用时按需创建，这里连同分组一起建出来。
        Path group = Files.createDirectories(store.getDirectory().resolve("城堡"));
        Path source = group.resolve("tower.qzbp");
        writeBlueprint(source);

        // 重命名改的是显示名，路径（含分组）不动。
        assertEquals(source, store.rename(source, "塔"));
        byte[] renamed = Files.readAllBytes(source);

        // 复制品落在来源所在的分组里，而不是被拽回根目录。
        Path copy = store.duplicate(source);
        assertEquals(group, copy.getParent());
        assertEquals("tower-copy.qzbp", copy.getFileName().toString());
        assertArrayEquals(renamed, Files.readAllBytes(copy));

        // 第二次复制继续顺延，且同样落在本分组。
        Path second = store.duplicate(source);
        assertEquals(group, second.getParent());
        assertEquals("tower-copy-2.qzbp", second.getFileName().toString());

        store.delete(copy);
        assertFalse(Files.exists(copy));
        assertTrue(Files.exists(source));
        assertEquals(2, countEntries(group, "*.qzbp"));
        // 重命名的临时文件建在**目标所在目录**（否则跨卷会退化成非原子替换），故这里查分组内；
        // 根目录也一并查，确保没有临时文件残留在任何一侧。
        assertEquals(0, countEntries(group, "*.tmp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.tmp"));
    }

    @Test
    public void groupSupportDoesNotWidenTheBoundaryBeyondOneLevel() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("deep-game"));
        Path deep = Files.createDirectories(store.getDirectory().resolve("a").resolve("b"))
            .resolve("deep.qzbp");
        writeBlueprint(deep);

        // 二级分组：位置越界，三种操作都要在碰文件之前拒绝。
        assertThrows(IllegalArgumentException.class, () -> store.delete(deep));
        assertThrows(IllegalArgumentException.class, () -> store.rename(deep, "Deep"));
        assertThrows(IllegalArgumentException.class, () -> store.duplicate(deep));
        assertTrue(Files.exists(deep));

        // 越界是纯粹的「位置」判定，不需要目标存在：dir/../x 同样按位置拒绝。
        assertThrows(
            IllegalArgumentException.class,
            () -> store.delete(store.getDirectory().resolve("..").resolve("outside.qzbp")));
    }

    @Test
    public void moveRelocatesTheFileAndCreatesTheGroupOnDemand() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("move-game"));
        Path source = store.save(header(), index -> emptyCell(), "move-source");
        byte[] original = Files.readAllBytes(source);

        Path moved = store.move(source, "城堡");

        assertEquals(store.getDirectory().resolve("城堡").resolve("move-source.qzbp"), moved);
        assertFalse(Files.exists(source));
        assertArrayEquals(original, Files.readAllBytes(moved));

        // 移回根目录：分组目录留着（那是用户建的分组，不随文件走），且已在原处时是幂等的空操作。
        Path back = store.move(moved, null);
        assertEquals(store.getDirectory().resolve("move-source.qzbp"), back);
        assertTrue(Files.isDirectory(store.getDirectory().resolve("城堡")));
        assertEquals(back, store.move(back, null));
    }

    @Test
    public void moveRefusesToOverwriteAnExistingNameAndRejectsBadInput() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("move-guard-game"));
        Path rootFile = store.save(header(), index -> emptyCell(), "dup-name");
        Path grouped = store.save(header(), index -> emptyCell(), "other-name");
        store.move(grouped, "castle");
        writeBlueprint(store.getDirectory().resolve("castle").resolve("dup-name.qzbp"));

        // 目标分组里已有同名文件：绝不覆盖（不带 REPLACE_EXISTING 的 move 由文件系统保证）。
        assertThrows(FileAlreadyExistsException.class, () -> store.move(rootFile, "castle"));
        assertTrue(Files.exists(rootFile));
        // 分组里仍是原来那两份（被移进去的 other-name + 先摆好的 dup-name），一份都没被覆盖。
        assertEquals(2, countEntries(store.getDirectory().resolve("castle"), "*.qzbp"));

        // 分组名非法一律在碰文件之前拒绝。
        assertThrows(IllegalArgumentException.class, () -> store.move(rootFile, "../outside"));
        assertThrows(IllegalArgumentException.class, () -> store.move(rootFile, "a/b"));
        assertThrows(IllegalArgumentException.class, () -> store.move(rootFile, "CON"));
        assertThrows(IllegalArgumentException.class, () -> store.move(rootFile, "  "));
        assertTrue(Files.exists(rootFile));
    }

    @Test
    public void moveAllKeepsGoingAndReportsPartialFailure() throws Exception {
        AtomicBlueprintStore store = new AtomicBlueprintStore(temporaryFolder.newFolder("move-batch-game"));
        Path first = store.save(header(), index -> emptyCell(), "batch-move-a");
        Path second = store.save(header(), index -> emptyCell(), "batch-move-b");
        Path missing = store.getDirectory().resolve("batch-move-missing.qzbp");

        AtomicBlueprintStore.MoveReport report =
            store.moveAll(Arrays.asList(first, second, missing), "group");

        // 一份失败不中止：能移的照移，失败份数与首个失败原因如实回报。
        assertFalse(report.isComplete());
        assertEquals(2, report.getMovedCount());
        assertEquals(1, report.getFailedCount());
        assertTrue(report.getFirstFailure() != null && !report.getFirstFailure().isEmpty());
        assertEquals(2, countEntries(store.getDirectory().resolve("group"), "*.qzbp"));
        assertEquals(0, countEntries(store.getDirectory(), "*.qzbp"));
    }

    private static void writeBlueprint(Path path) throws IOException {
        try (OutputStream output = Files.newOutputStream(path)) {
            QzbpCodec.write(Blueprint.builder(header()).append(emptyCell()).build(), output);
        }
    }

    private static String repeated(char character, int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int index = 0; index < count; index++) {
            builder.append(character);
        }
        return builder.toString();
    }

    private static BlueprintHeader header() {
        return new BlueprintHeader(ContentId.parse("qz_architect:capture/test"), "Capture", 1, 1, 1);
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }

    private static int countEntries(Path directory, String glob) throws IOException {
        int count = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, glob)) {
            for (Path ignored : entries) {
                count++;
            }
        }
        return count;
    }
}
