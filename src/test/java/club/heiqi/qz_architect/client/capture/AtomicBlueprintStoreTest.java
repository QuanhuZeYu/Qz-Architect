package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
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
