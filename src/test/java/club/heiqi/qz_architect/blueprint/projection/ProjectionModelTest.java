package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.server.ProjectionStore;

/**
 * 投影模型、虚拟容器与存档格式的用例。
 *
 * <p><b>为什么这几条必须有</b>：投影是<b>跨会话的玩家资产</b>——存档读不回来或读回来变了样，
 * 后果不是"这一次操作失败"而是"玩家标记的东西消失了"。容器的原子扣减同理：半扣会让材料账对不上，
 * 而账对不上时既没建成也没退还。</p>
 */
public class ProjectionModelTest {

    private static final byte[] QZBP = { 1, 2, 3, 4, 5, 6 };

    // ------------------------------------------------------------------ 容器

    /** 存入即累加；不同身份互不影响。 */
    @Test
    public void bufferAccumulatesByDistinctIdentity() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(new MaterialKey("minecraft:stone", 0, null), 3L);
        buffer.deposit(new MaterialKey("minecraft:stone", 0, null), 4L);
        buffer.deposit(new MaterialKey("minecraft:stone", 3, null), 1L);

        assertEquals(7L, buffer.amountOf(new MaterialKey("minecraft:stone", 0, null)));
        assertEquals(1L, buffer.amountOf(new MaterialKey("minecraft:stone", 3, null)));
        assertEquals(8L, buffer.totalAmount());
        assertEquals(2, buffer.size());
    }

    /**
     * <b>扣减是原子的</b>：存量不足时一点都不扣。
     *
     * <p>若改成"先扣一部分再返回 false"，调用方拿不到"被扣了多少"，容器与世界就会对不上账。</p>
     */
    @Test
    public void withdrawIsAllOrNothing() {
        MaterialBuffer buffer = new MaterialBuffer();
        MaterialKey stone = new MaterialKey("minecraft:stone", 0, null);
        buffer.deposit(stone, 5L);

        assertFalse(buffer.withdraw(stone, 6L));
        assertEquals("扣减失败必须保持原样", 5L, buffer.amountOf(stone));
        assertTrue(buffer.withdraw(stone, 5L));
        assertEquals(0L, buffer.amountOf(stone));
        assertTrue("扣空后身份应消失", buffer.isEmpty());
    }

    /** 需求量为 0 或负数属于调用方的编程错误：静默接受会掩盖"记账逻辑写反了"。 */
    @Test
    public void bufferRejectsNonPositiveAmounts() {
        MaterialBuffer buffer = new MaterialBuffer();
        MaterialKey stone = new MaterialKey("minecraft:stone", 0, null);
        assertThrows(IllegalArgumentException.class, () -> buffer.deposit(stone, 0L));
        assertThrows(IllegalArgumentException.class, () -> buffer.deposit(stone, -1L));
        buffer.deposit(stone, 1L);
        assertThrows(IllegalArgumentException.class, () -> buffer.withdraw(stone, 0L));
    }

    /**
     * <b>NBT 指纹参与身份判定</b>。
     *
     * <p>两份"同物品同损害值但 NBT 不同"的需求不能并成一条——那会让玩家填了一份、建造时发现另一份不足。
     * 指纹用字符串而不是哈希：哈希碰撞的后果正是这种静默并账。</p>
     */
    @Test
    public void materialIdentitySeparatesNbtFingerprints() {
        MaterialKey plain = new MaterialKey("minecraft:chest", 0, null);
        MaterialKey first = new MaterialKey("minecraft:chest", 0, "{Items:[1]}");
        MaterialKey second = new MaterialKey("minecraft:chest", 0, "{Items:[2]}");

        assertFalse(plain.equals(first));
        assertFalse(first.equals(second));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(first, 1L);
        buffer.deposit(second, 1L);
        assertEquals(2, buffer.size());
    }

    // ------------------------------------------------------------------ 存档

    /** 存档往返：所有字段逐字回来（这是"重启后投影还在"的全部依据）。 */
    @Test
    public void codecRoundTripsEveryField() throws Exception {
        Projection projection = sample();
        projection.setState(ProjectionState.BUILDING);
        projection.setProgress(128L, 4096L);
        projection.setLastBatchId(99L);
        projection.getBuffer().deposit(new MaterialKey("minecraft:stone", 0, null), 64L);
        projection.getBuffer().deposit(new MaterialKey("minecraft:chest", 3, "{Items:[]}"), 2L);

        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));

        assertEquals(projection.getId(), decoded.getId());
        assertEquals(projection.getOwnerId(), decoded.getOwnerId());
        assertEquals(projection.getOwnerName(), decoded.getOwnerName());
        assertEquals(projection.getDimension(), decoded.getDimension());
        assertEquals(projection.getOriginX(), decoded.getOriginX());
        assertEquals(projection.getOriginY(), decoded.getOriginY());
        assertEquals(projection.getOriginZ(), decoded.getOriginZ());
        assertEquals(projection.getTransform(), decoded.getTransform());
        assertEquals(projection.getLayer(), decoded.getLayer());
        assertEquals(projection.getMode(), decoded.getMode());
        assertEquals(projection.isForce(), decoded.isForce());
        assertEquals(projection.getCreatedAtMillis(), decoded.getCreatedAtMillis());
        assertEquals(ProjectionState.BUILDING, decoded.getState());
        assertEquals(128L, decoded.getDone());
        assertEquals(4096L, decoded.getTotal());
        assertEquals(99L, decoded.getLastBatchId());
        assertArrayEquals(QZBP, decoded.getQzbp());
        assertEquals(64L, decoded.getBuffer().amountOf(new MaterialKey("minecraft:stone", 0, null)));
        assertEquals(2L, decoded.getBuffer().amountOf(new MaterialKey("minecraft:chest", 3, "{Items:[]}")));
    }



    /** 被截断或篡改的存档必须抛，而不是"尽量读出能读的部分"。 */
    @Test
    public void codecRejectsCorruptedBytes() throws Exception {
        byte[] encoded = ProjectionCodec.encode(sample());
        byte[] truncated = new byte[encoded.length - 3];
        System.arraycopy(encoded, 0, truncated, 0, truncated.length);
        assertThrows(IOException.class, () -> ProjectionCodec.decode(truncated));

        byte[] wrongMagic = encoded.clone();
        wrongMagic[0] = 0;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(wrongMagic));

        byte[] wrongVersion = encoded.clone();
        wrongVersion[4] = 7;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(wrongVersion));

        assertThrows(IOException.class, () -> ProjectionCodec.decode(new byte[] { 1, 2, 3 }));
    }

    /** 状态码是持久化契约：显式映射、可逆，且不由枚举声明顺序决定。 */
    @Test
    public void stateCodesRoundTrip() throws Exception {
        for (ProjectionState state : ProjectionState.values()) {
            assertEquals(state, ProjectionCodec.stateOf(ProjectionCodec.stateCode(state)));
        }
        assertThrows(IOException.class, () -> ProjectionCodec.stateOf(9));
    }

    // ------------------------------------------------------------------ 文件存储

    /** 落盘 → 读回：世界目录下一个投影一份文件。 */
    @Test
    public void storeRoundTripsThroughDisk() throws Exception {
        File world = temporaryDirectory();
        Projection first = sample();
        Projection second = new Projection(
            2L, "owner-2", "Second", 1, 5, 70, 5,
            OrthogonalTransform.quarterTurnZ(), null, PlacementMode.SKIP_UNPLACEABLE, false, QZBP, 7L);


        assertTrue(ProjectionStore.save(world, first));
        assertTrue(ProjectionStore.save(world, second));

        List<Projection> loaded = ProjectionStore.loadAll(world);
        assertEquals(2, loaded.size());
        assertEquals("读回顺序按投影 id 升序", 1L, loaded.get(0).getId());
        assertEquals(2L, loaded.get(1).getId());
        assertEquals("owner-2", loaded.get(1).getOwnerId());
    }

    /** 删除后读不回来（取消投影必须同时删文件，否则重启会让它复活）。 */
    @Test
    public void storeDeleteRemovesTheFile() throws Exception {
        File world = temporaryDirectory();
        assertTrue(ProjectionStore.save(world, sample()));
        assertTrue(ProjectionStore.delete(world, 1L));
        assertTrue(ProjectionStore.loadAll(world).isEmpty());
        assertTrue("重复删除不是错误", ProjectionStore.delete(world, 1L));
    }

    /**
     * 读不动的存档必须被<b>改名隔离</b>并跳过，而不是每次启动都重读同一个坏文件。
     *
     * <p>同时它证明"坏文件不会拖垮整张投影表"：同一目录里的好投影照常读回。</p>
     */
    @Test
    public void storeQuarantinesCorruptedFiles() throws Exception {
        File world = temporaryDirectory();
        assertTrue(ProjectionStore.save(world, sample()));
        Path broken = ProjectionStore.directoryOf(world).resolve("2.qzproj");
        Files.write(broken, new byte[] { 9, 9, 9, 9 });

        List<Projection> loaded = ProjectionStore.loadAll(world);
        assertEquals("好投影必须照常读回", 1, loaded.size());
        assertFalse("坏文件必须被改名隔离", Files.exists(broken));
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(ProjectionStore.directoryOf(world))) {
            int quarantined = 0;
            for (Path path : stream) {
                if (path.getFileName().toString().contains(".broken-")) {
                    quarantined++;
                }
            }
            assertEquals("隔离件必须留在目录里供排查", 1, quarantined);
        }
    }

    /** 目录不存在时读回空表（服务端还没建过投影），不抛也不刷错误。 */
    @Test
    public void storeReturnsEmptyWhenNothingWasSaved() throws Exception {
        File world = temporaryDirectory();
        assertTrue(ProjectionStore.loadAll(world).isEmpty());
        assertTrue(ProjectionStore.loadAll(null).isEmpty());
    }

    // ------------------------------------------------------------------ 工具

    private static Projection sample() {
        return new Projection(
            1L,
            "00000000-0000-0000-0000-0000000000aa",
            "Tester",
            0,
            10,
            64,
            -20,
            OrthogonalTransform.quarterTurnX(),
            new LayerSpan(1, 2, 5),
            PlacementMode.STRICT,
            true,
            QZBP.clone(),
            123456789L);
    }

    private static File temporaryDirectory() throws Exception {
        return Files.createTempDirectory("projection-model").toFile();
    }
}
