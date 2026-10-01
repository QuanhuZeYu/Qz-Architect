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
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.placement.PagedRecordStore;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

public class IndexedBlueprintTest {


    @Test
    public void savedCaptureSupportsSplitHeaderAndIndependentLeasesWithoutOwningTheArchive() throws Exception {
        byte[] archive = encodedCells(769);
        QzbpCellRanges ranges = QzbpCellRanges.scan(archive, BlueprintDecodePolicy.defaultPolicy());
        byte[] prefix = Arrays.copyOf(archive, ranges.headerBytes());
        Path saved = Files.createTempFile("qz-capture-cells-", ".bin");
        try {
            Files.write(saved, Arrays.copyOfRange(archive, prefix.length, archive.length));
            IndexedBlueprint owner = new IndexedBlueprint(saved, prefix, BlueprintDecodePolicy.defaultPolicy());
            try (IndexedBlueprint lease = owner.retain()) {
                owner.close();
                validate(lease);
                Blueprint eager = PlacementBlueprints.decode(archive);
                assertEquals(eager.getCell(768), lease.getCell(768));
                assertEquals(eager.getCell(0), lease.getCell(0));
            }
            assertTrue(Files.exists(saved));
            // 关闭最后一份租约必须释放输入句柄；Windows 下带打开句柄的档案不能删除。
            Files.delete(saved);
            Files.write(saved, Arrays.copyOf(archive, archive.length + 1));
            try (IndexedBlueprint invalid = new IndexedBlueprint(saved, new byte[0], BlueprintDecodePolicy.defaultPolicy())) {
                assertThrows(BlueprintFormatException.class, () -> validate(invalid));
            }
        } finally { Files.deleteIfExists(saved); }
    }

    @Test
    public void randomReadsUseBoundedPagesAndCellsWithoutRescanning() throws Exception {
        byte[] bytes = encodedCells(769);
        Blueprint eager = PlacementBlueprints.decode(bytes);
        Path spill;
        try (IndexedBlueprint lazy = PlacementBlueprints.openBuild(bytes, BlueprintDecodePolicy.defaultPolicy())) {
            validate(lazy);
            Object shared = field(lazy, "definition");
            PagedRecordStore<?> index = (PagedRecordStore<?>) field(shared, "index");
            spill = ((TemporaryFileLease) field(field(index, "sink"), "lease")).path();
            assertTrue(Files.exists(spill));
            // §6.7 分离后缓存 Map 归 CellCache 所有（唯一可变读路径），断言强度不变。
            Map<?, ?> cache = (Map<?, ?>) field(field(shared, "cache"), "cells");
            List<Integer> order = new ArrayList<Integer>();
            for (int i = 0; i < lazy.getCellCount(); i++) order.add(Integer.valueOf(i));
            Collections.shuffle(order, new Random(10));
            for (Integer i : order) {
                assertEquals(eager.getCell(i.longValue()), lazy.getCell(i.longValue()));
                assertTrue(index.getResidentPageCount() <= 2);
                assertTrue(cache.size() <= 2);
            }
            // 破坏更早的 cell，后方随机访问仍成功，证明不会从头重新解析前缀。
            int start = Math.toIntExact(((long[]) index.get(0))[0]);
            ((byte[]) field(field(shared, "archive"), "bytes"))[start] = 0;
            cache.clear();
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
            policy(Long.MAX_VALUE, Long.MAX_VALUE, 180
                + ComponentData.BLOCK_ENTITY.toString().length()
                + ComponentData.MINECRAFT_1_7_10_NBT.getFormatId().toString().length())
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
            .maxDiscreteYawSteps(Long.MAX_VALUE).maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(Integer.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Integer.MAX_VALUE)
            .maxManifestEntries(Long.MAX_VALUE).build();
    }

    public static byte[] encodedCells(int count) throws Exception {
        return encodedCells(count, "test:block");
    }

    public static byte[] encodedCells(int count, String blockName) throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:indexed"), "定义", count * 16L, 1, 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(header, out);
        // 夹具同时用于真实变换；必须有合法实体 ID，不能再靠空 compound 绕过可信 NBT 校验。
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        java.io.DataOutputStream nbt = new java.io.DataOutputStream(payload);
        nbt.writeByte(10);
        nbt.writeUTF("");
        nbt.writeByte(8);
        nbt.writeUTF("id");
        nbt.writeUTF("test:entity");
        nbt.writeByte(0);
        for (int i = 0; i < count; i++) {
            BlueprintState state = LegacyBlockStateEncoding.opaque(ContentId.parse(blockName), i % 16);
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            for (int slot = 0; slot < CubicCell.VOLUME; slot++) ids.append(slot == 0 ? 1 : 0);
            writer.append(new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze(),
                new int[] { 0 }, new ComponentData[][] { { new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload.toByteArray()) } }));
        }
        writer.complete();
        return out.toByteArray();
    }

    private static void validate(IndexedBlueprint lazy) throws IOException {
        while (!lazy.isReady()) lazy.advance();
    }

    private static Path spill(IndexedBlueprint lazy) throws Exception {
        return ((TemporaryFileLease) field(field(field(lazy, "definition"), "index"), "sink", "lease")).path();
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
