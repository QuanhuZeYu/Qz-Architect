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
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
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

    // ------------------------------------------------------------------ 材料清单

    /**
     * 清单是"需要多少"的快照：重复登记同一身份<b>只改数量、不累加</b>。
     *
     * <p>累加形态在"重新算一次需求"（再编辑 / 移动后重新填充）时会翻倍，而那是个静默错误：
     * 玩家会看到需求量凭空变两倍。</p>
     */
    @Test
    public void manifestRecordsNeedsAsASnapshot() {
        MaterialManifest manifest = new MaterialManifest();
        MaterialKey stone = new MaterialKey("minecraft:stone", 0, null);

        manifest.record(stone, 10L);
        manifest.record(stone, 10L);

        assertEquals(10L, manifest.needOf(stone));
        assertEquals(1, manifest.size());
        assertFalse("只有清单为空才轮到短路分支", manifest.isEmpty());
        assertEquals(0L, manifest.needOf(new MaterialKey("minecraft:dirt", 0, null)));
    }

    /** 非正需求量属于调用方的编程错误：静默接受会掩盖"需求算成 0 了"。 */
    @Test
    public void manifestRejectsNonPositiveNeeds() {
        MaterialManifest manifest = new MaterialManifest();
        MaterialKey stone = new MaterialKey("minecraft:stone", 0, null);
        assertThrows(IllegalArgumentException.class, () -> manifest.record(stone, 0L));
        assertThrows(IllegalArgumentException.class, () -> manifest.record(stone, -1L));
        assertEquals(0L, manifest.needOf(stone));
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
        projection.getManifest().record(new MaterialKey("minecraft:stone", 0, null), 128L);
        projection.getManifest().record(new MaterialKey("minecraft:chest", 3, "{Items:[]}"), 4L);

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
        assertEquals("材料清单必须逐条往返（玩家重登后要看需要什么）",
            128L, decoded.getManifest().needOf(new MaterialKey("minecraft:stone", 0, null)));
        assertEquals(4L, decoded.getManifest().needOf(new MaterialKey("minecraft:chest", 3, "{Items:[]}")));
        assertEquals(2, decoded.getManifest().size());
    }

    /**
     * <b>旧版本（没有材料清单那一段）的存档必须照旧读得回来</b>。
     *
     * <p>投影是玩家资产，存档格式只做加法：{@code VERSION 1} 在容器表之后追加了清单表，
     * {@code VERSION 0} 的文件里没有这一段。这里按 v0 的字节布局合成一份最小存档——布局就是契约本身，
     * 因此这条用例与实现的字段顺序耦合是<b>故意的</b>（顺序变了它就必须一起改，而那正是要拦住的改动）。</p>
     */
    @Test
    public void codecReadsVersionZeroFilesWithoutManifest() throws Exception {
        Projection decoded = ProjectionCodec.decode(versionZeroFile());

        assertEquals(5L, decoded.getId());
        assertEquals("owner", decoded.getOwnerId());
        assertEquals(0, decoded.getOriginY());
        assertEquals("容器内容必须照旧读回",
            7L, decoded.getBuffer().amountOf(new MaterialKey("minecraft:stone", 0, null)));
        assertTrue("v0 里没有清单：读出来必须是空的（第一次填充会重新算出来并写回）",
            decoded.getManifest().isEmpty());
    }

    /** 按 {@code VERSION 0} 的布局合成一份最小存档（字段顺序与 {@link ProjectionCodec} 的 v0 分支一一对应）。 */
    private static byte[] versionZeroFile() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(128);
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeInt(0x515A504A);
        output.writeByte(0);
        output.writeLong(5L);
        writeVersionZeroText(output, "owner");
        writeVersionZeroText(output, "Owner");
        output.writeInt(0);
        output.writeInt(7);
        output.writeInt(0);
        output.writeInt(-3);
        output.write(OrthogonalTransform.identity().toByteArray());
        output.writeByte(0);
        output.writeByte(0);
        output.writeInt(0);
        output.writeInt(0);
        output.writeByte(PlacementMode.STRICT.getCode());
        output.writeByte(0);
        output.writeByte(0);
        output.writeLong(0L);
        output.writeLong(0L);
        output.writeLong(0L);
        output.writeLong(11L);
        output.writeInt(1);
        writeVersionZeroText(output, "minecraft:stone");
        output.writeInt(0);
        output.writeByte(0);
        output.writeLong(7L);
        output.writeInt(QZBP.length);
        output.write(QZBP);
        output.flush();
        return bytes.toByteArray();
    }

    private static void writeVersionZeroText(java.io.DataOutputStream output, String text) throws Exception {
        byte[] raw = text.getBytes("UTF-8");
        output.writeShort(raw.length);
        output.write(raw);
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

    /**
     * 材料身份的指纹标志位取值非法时按<b>数据损坏</b>拒绝，与 layer / force 标志同口径。
     *
     * <p>不校验的后果不是"读不出来"，而是<b>静默降级</b>：非法位被当成"无 NBT"，投影以少了 NBT 的
     * 身份加载——文件既不抛异常也不被隔离，资产降级没有任何痕迹。</p>
     */
    @Test
    public void codecRejectsAnInvalidMaterialFingerprintFlag() throws Exception {
        Projection projection = sample();
        projection.getBuffer().deposit(new MaterialKey("minecraft:stone", 0, null), 1L);
        byte[] encoded = ProjectionCodec.encode(projection);

        int flagAt = fingerprintFlagOffset(encoded);
        assertEquals("前置：该偏移处应当是合法的 0", 0, encoded[flagAt]);
        encoded[flagAt] = 7;

        assertThrows(IOException.class, () -> ProjectionCodec.decode(encoded));
    }

    /** 世界范围必须往返：它是客户端在世界里画出「这里有一份投影」的唯一依据。 */
    @Test
    public void theWorldBoxSurvivesTheRoundTrip() throws Exception {
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(sampleWithBounds()));

        assertEquals(10, decoded.getBounds().minX());
        assertEquals(64, decoded.getBounds().minY());
        assertEquals(-20, decoded.getBounds().minZ());
        assertEquals(4L, decoded.getBounds().sizeX());
        assertEquals(6L, decoded.getBounds().sizeY());
        assertEquals(3L, decoded.getBounds().sizeZ());
    }

    /**
     * v1 文件（有材料清单、没有世界范围）必须照旧读得出来，而且范围是<b>未知</b>。
     *
     * <p>只断言「锚点还是文件里那一个」抓不住版本判断写错：范围段读错位置时锚点根本没被碰过，照样相等。
     * 判据写成 {@code >=} 时这条用例确实会红，但<b>红在 {@code decode} 抛异常</b>——多读走的那 25 字节
     * 凑出的尺寸有一个是 0，被 {@code PlacementBounds.at} 拒绝，老档案因此会被判损坏并隔离，
     * 下面那句 {@code assertNull} 根本走不到。所以这里同时断变换矩阵原样读回：那是唯一不靠异常兜底、
     * 能区分「位置读对了但内容读错了」的断言。</p>
     */
    @Test
    public void versionOneFilesStillLoadWithAnUnknownWorldBox() throws Exception {
        byte[] v1 = withoutBox(ProjectionCodec.encode(sampleWithBounds()));

        Projection decoded = ProjectionCodec.decode(v1);

        assertEquals(1L, decoded.getId());
        assertEquals(10, decoded.getOriginX());
        assertEquals(64, decoded.getOriginY());
        assertEquals(-20, decoded.getOriginZ());
        assertNull("v1 里没有世界范围，只能是未知", decoded.getBounds());
        assertArrayEquals(
            OrthogonalTransform.quarterTurnX().toByteArray(), decoded.getTransform().toByteArray());
    }

    /** 把 v2 存档剥成 v1：去掉世界范围段、版本号改回 1，其余字节原样（含容器表与清单表）。 */
    private static byte[] withoutBox(byte[] encoded) {
        int at = 4 + 1 + 8;
        at += 2 + textLength(encoded, at);
        at += 2 + textLength(encoded, at);
        at += 4 * 4;
        int boxBytes = 1 + 6 * 4;
        byte[] stripped = new byte[encoded.length - boxBytes];
        System.arraycopy(encoded, 0, stripped, 0, at);
        System.arraycopy(encoded, at + boxBytes, stripped, at, encoded.length - at - boxBytes);
        stripped[4] = 1;
        return stripped;
    }

    private static int textLength(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    /** 按存档布局定位「第一条容器条目的指纹标志位」（布局即契约，见 {@link #versionZeroFile()}）。 */
    private static int fingerprintFlagOffset(byte[] encoded) {
        int at = 4 + 1 + 8;
        at += 2 + "00000000-0000-0000-0000-0000000000aa".length();
        at += 2 + "Tester".length();
        at += 4 * 4;
        // VERSION 2 起：世界范围段写在 origin 之后、变换矩阵之前（标志位 + 6 个 int，长度恒定）
        at += 1 + 6 * 4;
        at += 9;
        at += 1 + 1 + 4 + 4;
        at += 1 + 1 + 1;
        at += 8 * 4;
        at += 4;
        int nameLength = ((encoded[at] & 0xFF) << 8) | (encoded[at + 1] & 0xFF);
        at += 2 + nameLength + 4;
        return at;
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

    /** 带世界范围的样本：与 {@link #sample()} 的锚点一致。 */
    private static Projection sampleWithBounds() {
        Projection projection = sample();
        projection.setBounds(PlacementBounds.at(10, 64, -20, 4, 6, 3));
        return projection;
    }

    private static File temporaryDirectory() throws Exception {
        return Files.createTempDirectory("projection-model").toFile();
    }
}
