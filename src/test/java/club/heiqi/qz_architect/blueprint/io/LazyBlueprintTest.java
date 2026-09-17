package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

/**
 * 按需解码的 {@link LazyBlueprint}：内容必须与整份物化解码逐格一致，且内存有界。
 *
 * <p>它要防住的回归有两类：① 按需解码与整份解码结果分叉（那会让"省内存"变成"放错方块"）；
 * ② 缓存无界（那等于换了个名字的全量物化）。</p>
 */
public class LazyBlueprintTest {

    @Test
    public void lazyDecodingMatchesFullyMaterializedDecodingCellByCell() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:lazy"), "Lazy", 40, 20, 24);
        Blueprint materialized = build(header);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(materialized, output);
        byte[] qzbp = output.toByteArray();

        LazyBlueprint lazy = new LazyBlueprint(qzbp, BlueprintDecodePolicy.strictDefaults(), 2);

        assertEquals(header, lazy.getHeader());
        assertEquals(materialized.getCellCount(), lazy.getCellCount());
        for (long index = 0; index < materialized.getCellCount(); index++) {
            assertEquals("cell " + index + " 必须与整份解码一致",
                materialized.getCell(index), lazy.getCell(index));
        }
    }

    @Test
    public void randomAccessIncludingBackwardSeeksStaysCorrect() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:seek"), "Seek", 40, 20, 24);
        Blueprint materialized = build(header);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(materialized, output);
        LazyBlueprint lazy = new LazyBlueprint(output.toByteArray(), BlueprintDecodePolicy.strictDefaults(), 1);

        long[] order = { 5L, 0L, 7L, 3L, 7L, 1L, 6L };
        for (long index : order) {
            assertEquals("乱序/回退访问也必须取到同一格", materialized.getCell(index), lazy.getCell(index));
        }
    }

    /** 内存有界：缓存永远不会超过构造时给的上界。 */
    @Test
    public void cacheNeverExceedsItsBound() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:cache"), "Cache", 64, 16, 16);
        Blueprint materialized = build(header);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(materialized, output);
        LazyBlueprint lazy = new LazyBlueprint(output.toByteArray(), BlueprintDecodePolicy.strictDefaults(), 3);

        for (long index = 0; index < materialized.getCellCount(); index++) {
            lazy.getCell(index);
            assertTrue("缓存必须始终有界，实际 " + lazy.getCachedCellCount(),
                lazy.getCachedCellCount() <= 3);
        }
    }

    @Test
    public void indexBoundsAndLimitsAreStillEnforced() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:bounds"), "Bounds", 17, 1, 1);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(build(header), output);
        byte[] qzbp = output.toByteArray();

        LazyBlueprint lazy = new LazyBlueprint(qzbp, BlueprintDecodePolicy.strictDefaults());
        assertThrows(IndexOutOfBoundsException.class, () -> lazy.getCell(-1L));
        assertThrows(IndexOutOfBoundsException.class, () -> lazy.getCell(lazy.getCellCount()));

        assertThrows("空的 QZBP 必须当场拒绝", BlueprintFormatException.class,
            () -> new LazyBlueprint(new byte[0], BlueprintDecodePolicy.strictDefaults()));
        assertThrows("损坏的头部必须当场拒绝", BlueprintFormatException.class,
            () -> new LazyBlueprint(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }, BlueprintDecodePolicy.strictDefaults()));
        assertThrows("cell 数超限必须在打开时报出", BlueprintTooLargeException.class,
            () -> new LazyBlueprint(qzbp, BlueprintDecodePolicy.builder()
                .maxDimension(512)
                .maxCellCount(1)
                .maxStringBytes(65536)
                .maxTotalStringBytes(4L * 1024 * 1024)
                .maxTotalStates(65536)
                .maxPropertiesPerState(64)
                .maxTotalProperties(262144)
                .maxDiscreteYawSteps(64)
                .maxTileEntityPayloadBytes(1024L * 1024)
                .maxDecompressedTileEntityPayloadBytes(4L * 1024 * 1024)
                .build()));
    }

    /** 构造一个每格内容都不同的蓝图：这样"取错格"会立刻暴露成不一致。 */
    private static Blueprint build(BlueprintHeader header) {
        Blueprint.Builder builder = Blueprint.builder(header);
        for (long index = 0; index < header.getCellCount(); index++) {
            builder.append(cell((int) (index % 15) + 1, index % 7 == 0));
        }
        return builder.build();
    }

    private static CubicCell cell(int marker, boolean withTileEntity) {
        ContentId type = ContentId.parse("test:block" + marker);
        BlueprintState state = BlueprintState.content(type, new ContentId[0], new StateValue[0]);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 ? 1 : 0);
        }
        int[] tileEntityIndices = withTileEntity ? new int[] { 0 } : new int[0];
        TileEntityData[] tileEntities = withTileEntity
            ? new TileEntityData[] { new TileEntityData(new byte[] { 10, 0, 0, (byte) marker }) }
            : new TileEntityData[0];
        return new CubicCell(new BlueprintState[] { BlueprintState.empty(), state },
            ids.freeze(), tileEntityIndices, tileEntities);
    }
}
