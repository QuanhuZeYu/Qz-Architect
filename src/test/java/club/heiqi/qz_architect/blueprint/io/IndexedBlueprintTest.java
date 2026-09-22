package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PagedRecordStore;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

public class IndexedBlueprintTest {


    @Test
    public void randomReadsUseBoundedPagesAndCellsWithoutRescanning() throws Exception {
        byte[] bytes = encodedCells(769);
        Blueprint eager = PlacementBlueprints.decode(bytes);
        Path spill;
        try (IndexedBlueprint lazy = PlacementBlueprints.openBuild(bytes, BlueprintDecodePolicy.defaultPolicy())) {
            validate(lazy);
            Object shared = field(lazy, "definition");
            PagedRecordStore<?> index = (PagedRecordStore<?>) field(shared, "index");
            spill = (Path) field(field(index, "sink"), "path");
            assertTrue(Files.exists(spill));
            List<Integer> order = new ArrayList<Integer>();
            for (int i = 0; i < lazy.getCellCount(); i++) order.add(Integer.valueOf(i));
            Collections.shuffle(order, new Random(10));
            for (Integer i : order) {
                assertEquals(eager.getCell(i.longValue()), lazy.getCell(i.longValue()));
                assertTrue(index.getResidentPageCount() <= 2);
                assertTrue(((Map<?, ?>) field(shared, "cells")).size() <= 2);
            }
            // 破坏更早的 cell，后方随机访问仍成功，证明不会从头重新解析前缀。
            int start = ((int[]) index.get(0))[0];
            ((byte[]) field(shared, "bytes"))[start] = 0;
            ((Map<?, ?>) field(shared, "cells")).clear();
            assertEquals(eager.getCell(768), lazy.getCell(768));
        }
        assertFalse(Files.exists(spill));
    }

    @Test
    public void cancellingLeasesAndReadFailureReleaseOnlyOwnedIndex() throws Exception {
        byte[] bytes = encodedCells(769);
        Path unrelated = Files.createTempFile("qz-architect-definition-other-", ".idx");
        try {
            IndexedBlueprint owner = PlacementBlueprints.openBuild(bytes, BlueprintDecodePolicy.defaultPolicy());
            IndexedBlueprint budget = owner.retain();
            for (int i = 0; i < 513; i++) owner.advance();
            Path spill = spill(owner);
            owner.close();
            owner.close();
            assertTrue(Files.exists(spill));
            validate(budget);
            assertNotNull(budget.getCell(768));
            budget.close();
            assertFalse(Files.exists(spill));
            assertTrue(Files.exists(unrelated));

            try (IndexedBlueprint failing = PlacementBlueprints.openBuild(bytes, BlueprintDecodePolicy.defaultPolicy())) {
                validate(failing);
                Object index = field(field(failing, "definition"), "index");
                Object sink = field(index, "sink");
                Path failedSpill = spill(failing);
                // 真实文件句柄故障，不给生产来源增加测试分支。
                ((RandomAccessFile) field(sink, "file")).close();
                assertThrows(IOException.class, () -> failing.getCell(0));
                assertFalse(Files.exists(failedSpill));
                assertThrows(IOException.class, () -> failing.getCell(768));
            }
        } finally {
            Files.deleteIfExists(unrelated);
        }
    }

    @Test
    public void fullInputLimitsAndTailAreCheckedBeforeReadyAndCleanUp() throws Exception {
        byte[] bytes = encodedCells(769);
        byte[] trailing = Arrays.copyOf(bytes, bytes.length + 1);
        try (IndexedBlueprint lazy = PlacementBlueprints.openBuild(trailing, BlueprintDecodePolicy.defaultPolicy())) {
            for (int i = 0; i < 513; i++) lazy.advance();
            Path spill = spill(lazy);
            assertThrows(BlueprintFormatException.class, () -> validate(lazy));
            assertFalse(Files.exists(spill));
            assertFalse(lazy.isReady());
        }
        byte[] small = encodedCells(3);
        // 同一 cell 单独都合法，跨 cell 的状态、属性、字符串累计均不能重置。
        for (BlueprintDecodePolicy policy : new BlueprintDecodePolicy[] {
            policy(2, Long.MAX_VALUE, Long.MAX_VALUE),
            policy(Long.MAX_VALUE, 5, Long.MAX_VALUE),
            policy(Long.MAX_VALUE, Long.MAX_VALUE, 180)
        }) {
            assertThrows(BlueprintTooLargeException.class, () -> QzbpCodec.read(new ByteArrayInputStream(small), policy));
            try (IndexedBlueprint lazy = PlacementBlueprints.openBuild(small, policy)) {
                lazy.advance();
                assertFalse(lazy.isReady());
                assertThrows(BlueprintTooLargeException.class, () -> validate(lazy));
                assertFalse(lazy.isReady());
            }
        }
    }

    public static BlueprintDecodePolicy policy(long states, long properties, long strings) {
        return BlueprintDecodePolicy.builder().maxDimension(Long.MAX_VALUE).maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(Long.MAX_VALUE).maxTotalStringBytes(strings).maxTotalStates(states)
            .maxPropertiesPerState(Long.MAX_VALUE).maxTotalProperties(properties)
            .maxDiscreteYawSteps(Long.MAX_VALUE).maxTileEntityPayloadBytes(Integer.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Integer.MAX_VALUE).build();
    }

    public static byte[] encodedCells(int count) throws Exception {
        return encodedCells(count, "test:block");
    }

    public static byte[] encodedCells(int count, String blockName) throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:indexed"), "定义", count * 16L, 1, 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(header, out);
        for (int i = 0; i < count; i++) {
            BlueprintState state = LegacyBlockStateEncoding.opaque(ContentId.parse(blockName), i % 16);
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            for (int slot = 0; slot < CubicCell.VOLUME; slot++) ids.append(slot == 0 ? 1 : 0);
            writer.append(new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze(),
                new int[] { 0 }, new TileEntityData[] { new TileEntityData(new byte[] { 10, 0, 0, 0 }) }));
        }
        writer.complete();
        return out.toByteArray();
    }

    private static void validate(IndexedBlueprint lazy) throws IOException {
        while (!lazy.isReady()) lazy.advance();
    }

    private static Path spill(IndexedBlueprint lazy) throws Exception {
        return (Path) field(field(field(lazy, "definition"), "index"), "sink", "path");
    }

    private static Object field(Object target, String... names) throws Exception {
        for (String name : names) {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            target = field.get(target);
        }
        return target;
    }
}
