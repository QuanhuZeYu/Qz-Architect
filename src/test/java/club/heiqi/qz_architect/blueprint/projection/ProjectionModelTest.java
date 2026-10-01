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
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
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
        buffer.deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 3L);
        buffer.deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 4L);
        buffer.deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 3, null), 1L);

        assertEquals(7L, buffer.amountOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null)));
        assertEquals(1L, buffer.amountOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 3, null)));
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
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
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
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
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
        MaterialIdentity plain = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, null);
        MaterialIdentity first = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, "{Items:[1]}");
        MaterialIdentity second = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, "{Items:[2]}");

        assertFalse(plain.equals(first));
        assertFalse(first.equals(second));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(first, 1L);
        buffer.deposit(second, 1L);
        assertEquals(2, buffer.size());
    }

    // ------------------------------------------------------------------ 材料清单

    /** 重复片、迟到片不能二次累加；新代缩水清空旧键且资产不受影响。 */
    @Test
    public void manifestCommitsEachPrefixOnceAndResetsTheEntireGeneration() throws Exception {
        Projection projection = sample();
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        MaterialIdentity dirt = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:dirt", 0, null);
        projection.getBuffer().deposit(stone, 40L);
        projection.setSuppliedTotals(java.util.Collections.singletonMap(stone, Long.valueOf(80L)));
        long old = projection.beginBudget("first", 10L);
        assertTrue(projection.advanceBudget(old, 0L, 4L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 6L))));
        assertFalse(projection.advanceBudget(old, 0L, 4L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 6L))));
        Projection resumed = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertFalse(resumed.advanceBudget(old, 0L, 4L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 6L))));
        assertTrue(resumed.advanceBudget(old, 4L, 10L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 4L))));
        assertEquals(10L, resumed.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(stone)));
        assertEquals(BudgetStatus.VALID, resumed.getBudget().getStatus());
        long next = resumed.beginBudget("second", 10L);
        assertTrue(resumed.getManifest().isEmpty());
        assertEquals(0L, resumed.getBudget().getScannedPrefix());
        assertFalse(resumed.advanceBudget(old, 4L, 10L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 4L))));
        assertFalse(resumed.failBudget(old, 4L));
        assertTrue(resumed.advanceBudget(next, 0L, 10L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(dirt, 2L))));
        assertEquals(0L, resumed.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(stone)));
        assertEquals(2L, resumed.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(dirt)));
        assertEquals(40L, resumed.getBuffer().amountOf(stone));
        assertEquals(Long.valueOf(80L), resumed.getSuppliedTotals().get(stone));
    }

    /** 聚合溢出发生在整片中途时，前缀和先前键也必须原样保留。 */
    @Test
    public void manifestRejectsInvalidOrOverflowingSlicesAtomically() {
        Projection projection = sample();
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        MaterialIdentity dirt = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:dirt", 0, null);
        long generation = projection.beginBudget("overflow", 10L);
        assertTrue(projection.advanceBudget(generation, 0L, 1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, Long.MAX_VALUE))));
        java.util.Map<MaterialIdentity, Long> slice = new java.util.LinkedHashMap<MaterialIdentity, Long>();
        slice.put(dirt, 2L);
        slice.put(stone, 1L);
        assertThrows(ArithmeticException.class, () -> projection.advanceBudget(generation, 1L, 2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(slice)));
        assertEquals(0L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(dirt)));
        assertEquals(Long.MAX_VALUE, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(stone)));
        assertEquals(1L, projection.getBudget().getScannedPrefix());
        for (long amount : new long[] { 0L, -1L }) {
            assertThrows(IllegalArgumentException.class, () -> projection.advanceBudget(generation, 1L, 2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(dirt, amount))));
        }
        assertThrows(IllegalArgumentException.class, () -> projection.advanceBudget(generation, 1L, 1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(slice)));
        assertThrows(IllegalArgumentException.class, () -> projection.advanceBudget(generation, 1L, 11L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(slice)));
        assertTrue(projection.failBudget(generation, 1L));
        assertFalse(projection.advanceBudget(generation, 1L, 2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(dirt, 2L))));
        assertEquals(1L, projection.getBudget().getScannedPrefix());
        assertEquals(BudgetStatus.FAILED, projection.getBudget().getStatus());
    }

    /** 流体与物品贡献共享提交门；溢出不能留下半片，迟到片不能伪装完整。 */
    @Test
    public void semanticFluidBudgetCommitsAtomicallyAndResetsWithGeneration() throws Exception {
        Projection projection = sample();
        club.heiqi.qz_architect.blueprint.fluid.FluidRequirement fluid =
            new club.heiqi.qz_architect.blueprint.fluid.FluidRequirement(
                club.heiqi.qz_architect.blueprint.model.ContentId.parse("minecraft:water"), 1000L,
                club.heiqi.qz_architect.blueprint.model.ContentId.parse("qz_architect:fluid_units"));
        MaterialRequirement stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(
            club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null));
        long generation = projection.beginBudget("fluids", 4L);
        long maximum = Long.MAX_VALUE / fluid.units() * fluid.units();
        assertTrue(projection.advanceBudget(generation, 0L, 1L, java.util.Collections.emptyMap(),
            java.util.Collections.singletonMap(fluid, maximum)));
        assertFalse(projection.advanceBudget(generation, 0L, 1L, java.util.Collections.emptyMap(),
            java.util.Collections.singletonMap(fluid, 1000L)));
        assertThrows(ArithmeticException.class, () -> projection.advanceBudget(generation, 1L, 2L,
            java.util.Collections.singletonMap(stone, 2L), java.util.Collections.singletonMap(fluid, 1000L)));
        assertEquals(1L, projection.getBudget().getScannedPrefix());
        assertEquals(0L, projection.getManifest().needOf(stone));
        assertEquals(Long.valueOf(maximum), projection.getManifest().fluidRequirements().get(fluid));
        Projection restored = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertFalse(restored.hasSemanticBudget());
        assertTrue(projection.hasSemanticBudget());
        long next = projection.beginBudget("fluids-next", 4L);
        assertTrue(projection.getManifest().isEmpty());
        assertFalse(projection.advanceBudget(generation, 1L, 2L, java.util.Collections.emptyMap(),
            java.util.Collections.singletonMap(fluid, 1000L)));
        assertTrue(projection.advanceBudget(next, 0L, 4L, java.util.Collections.emptyMap(),
            java.util.Collections.singletonMap(fluid, 1000L)));
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        assertFalse(projection.getManifest().isEmpty());
    }

    /** 解析失败连体积都未知时，不得借伪造体积或旧贡献展示进度。 */
    @Test
    public void undecodableBlueprintFailureHasNoFabricatedVolume() throws Exception {
        Projection projection = sample();
        long old = projection.beginBudget("before-error", 10L);
        assertTrue(projection.advanceBudget(old, 0L, 4L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 5L))));
        long failed = projection.failBudget("decode-error");
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertTrue(failed > old);
        assertEquals(BudgetStatus.FAILED, decoded.getBudget().getStatus());
        assertEquals(0L, decoded.getBudget().getExpectedVolume());
        assertEquals(0L, decoded.getBudget().getScannedPrefix());
        assertTrue(decoded.getManifest().isEmpty());
        for (BudgetStatus status : new BudgetStatus[] { BudgetStatus.PARTIAL, BudgetStatus.VALID }) {
            assertThrows(IllegalArgumentException.class, () -> new BudgetSnapshot(status, failed, "bad", 0L, 0L));
        }
    }

    // ------------------------------------------------------------------ 存档

    /** 存档往返：所有字段逐字回来（这是"重启后投影还在"的全部依据）。 */
    @Test
    public void codecRoundTripsEveryField() throws Exception {
        Projection projection = sample();
        projection.setState(ProjectionState.BUILDING);
        projection.setProgress(128L, 4096L);
        projection.setLastBatchId(99L);
        projection.getBuffer().deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 64L);
        projection.getBuffer().deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 3, "{Items:[]}"), 2L);
        long generation = projection.beginBudget("roundtrip", 4096L);
        java.util.Map<MaterialIdentity, Long> needs = new java.util.LinkedHashMap<MaterialIdentity, Long>();
        needs.put(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 128L);
        needs.put(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 3, "{Items:[]}"), 4L);
        projection.advanceBudget(generation, 0L, 4096L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(needs));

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
        assertEquals(64L, decoded.getBuffer().amountOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null)));
        assertEquals(2L, decoded.getBuffer().amountOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 3, "{Items:[]}")));
        assertEquals("材料清单必须逐条往返（玩家重登后要看需要什么）",
            128L, decoded.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null))));
        assertEquals(4L, decoded.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 3, "{Items:[]}"))));
        assertEquals(2, decoded.getManifest().size());
    }

    /**
     * <b>VERSION 0（没有材料清单那一段）的旧格式存档必须被拒绝，且原始文件原样留在磁盘上。</b>
     *
     * <p>本用例原名 {@code codecReadsVersionZeroFilesWithoutManifest}（断言 v0 照旧读得回来）；
     * Q21 裁定<b>就地改写为反向拒收</b>、不删除——"拒绝旧档"是新防线，必须有用例承接。H5 不承认旧格式：
     * v0 不加载、不补算、不迁移、不删除。</p>
     *
     * <p>拒绝原因是<b>版本</b>而不是损坏，因此抛特有类型并携带实际版本；存储层据此保留原路径而不是走隔离
     * 改名。这里把字节写进真实投影目录走完整链路：不加载 + 原路径字节保留 + 无隔离件 + 日志四要素。</p>
     */
    @Test
    public void codecRejectsVersionZeroFilesWithoutManifest() throws Exception {
        assertVersionRejectedInPlace(temporaryDirectory(), "5.qzproj", versionZeroFile(), 0);
    }

    /**
     * 按 {@code VERSION 0} 的布局合成一份旧格式存档（字段顺序与当时的布局一一对应）。
     *
     * <p>现在它只作为"必须被拒绝的旧档样本"：与实现字段顺序的耦合仍是<b>故意的</b>——本版本不再有 v0 分支，
     * 这份样本证明拒绝发生在读任何字段之前（版本字节即判据），而不需要 v0 的布局再能读通。</p>
     */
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
        assertThrows(UnsupportedProjectionVersionException.class, () -> ProjectionCodec.decode(wrongVersion));

        assertThrows(IOException.class, () -> ProjectionCodec.decode(new byte[] { 1, 2, 3 }));
    }

    /**
     * 材料身份的指纹标志位取值非法时按<b>数据损坏</b>拒绝，与 layer / force 标志同口径。
     *
     * <p>不校验的后果不是"读不出来"，而是<b>静默降级</b>：非法位被当成"无 NBT"，投影以少了 NBT 的
     * 身份加载——文件既不抛异常也不被隔离，资产降级没有任何痕迹。</p>
     */
    @Test
    public void codecRejectsAnInvalidMaterialIdentityLength() throws Exception {
        Projection projection = sample();
        projection.getBuffer().deposit(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null), 1L);
        byte[] encoded = ProjectionCodec.encode(projection);

        int identityAt = fieldOffsets(encoded).get("buffer").intValue() + 4;
        java.nio.ByteBuffer.wrap(encoded).putInt(identityAt,Integer.MAX_VALUE);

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
     * <b>当前版本允许"算不出世界范围"</b>：{@code hasBox == 0} 落盘后必须原样往返成 {@code null}。
     *
     * <p>缺框是当前格式域内的合法状态（蓝图读不回来 / 受理时未算出），与旧档无关。若把它判成损坏，
     * 一份合法的当前投影会被隔离改名——这正是这条用例拦住的反向错误（旧兼容分支删除后最容易踩的就是它）。</p>
     */
    @Test
    public void theWorldBoxMayBeUnknownInTheCurrentVersion() throws Exception {
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(sample()));

        assertNull("hasBox=0 必须原样往返成未知，而不是被当成损坏", decoded.getBounds());
        assertEquals(1L, decoded.getId());
        assertEquals(10, decoded.getOriginX());
        assertEquals(64, decoded.getOriginY());
        assertEquals(-20, decoded.getOriginZ());
        assertArrayEquals(
            OrthogonalTransform.quarterTurnX().toByteArray(), decoded.getTransform().toByteArray());
    }

    /**
     * <b>v1 文件（有材料清单、没有世界范围）必须被拒绝，并报出它自己的版本号。</b>
     *
     * <p>本用例原名 {@code versionOneFilesStillLoadWithAnUnknownWorldBox}（断言 v1 照旧读得出来、
     * 范围未知）；Q21 裁定就地改写为反向拒收、不删除。v1 与 v0 只差版本字节，因此与上面那条共用同一条
     * 拒绝链——它多证明一件事：<b>不能把"当前版本也允许缺框"当成"v1 可以读"</b>，缺框合法的前提是版本
     * 已经是当前版本。</p>
     */
    @Test
    public void versionOneFilesAreRejectedWithTheirActualVersion() throws Exception {
        byte[] v1 = withoutBox(versionTwoFile(1L));

        assertVersionRejectedInPlace(temporaryDirectory(), "1.qzproj", v1, 1);
    }

    /** 把 v2 存档剥成一份真实的 v1 文件：去掉世界范围段、版本号改回 1，其余字节原样（含容器表与清单表）。 */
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

    /** 状态码是持久化契约：显式映射、可逆，且不由枚举声明顺序决定。 */
    @Test
    public void stateCodesRoundTrip() throws Exception {
        for (ProjectionState state : ProjectionState.values()) {
            assertEquals(state, ProjectionCodec.stateOf(ProjectionCodec.stateCode(state)));
        }
        assertThrows(IOException.class, () -> ProjectionCodec.stateOf(9));
    }

    /** 当前格式必须完整保留将来供料、预算与终结所需的责任，不把 S 夹到 M。 */
    @Test
    public void futureAssetFieldsRoundTripWithoutClampingSupplyToBudget() throws Exception {
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        MaterialIdentity chest = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, "{Items:[]}");
        for (BudgetStatus status : BudgetStatus.values()) {
            Projection projection = sample();
            projection.setState(ProjectionState.CLOSING);
            projection.setLastSupplyRequestId(31L);
            projection.setLastBuildRequestId(47L);
            projection.setBuildAccepted(true);
            projection.setSuppliedTotals(java.util.Collections.singletonMap(stone, Long.valueOf(80L)));
            projection.getBuffer().deposit(chest, 17L);

            projection.setClosing("00000000-0000-0000-0000-0000000000bb", 53L,
                java.util.Collections.singletonMap(chest, Long.valueOf(20L)));
            if (status != BudgetStatus.UNKNOWN) {
                long generation = projection.beginBudget("qzbp/transform/policy/environment", 100L);
                projection.advanceBudget(generation, 0L, status == BudgetStatus.VALID ? 100L : 12L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 60L)));
                if (status == BudgetStatus.FAILED) {
                    projection.failBudget(generation, 12L);
                }
            }

            Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
            assertEquals(projection.getSuppliedTotals(), decoded.getSuppliedTotals());
            assertEquals(status == BudgetStatus.UNKNOWN ? 0L : 60L, decoded.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(stone)));
            assertEquals(17L, decoded.getBuffer().amountOf(chest));
            assertEquals(31L, decoded.getLastSupplyRequestId());
            assertEquals(47L, decoded.getLastBuildRequestId());
            assertTrue(decoded.isBuildAccepted());
            assertEquals(ProjectionState.CLOSING, decoded.getState());
            assertEquals(projection.getClosingRecipient(), decoded.getClosingRecipient());
            assertEquals(53L, decoded.getClosingRequestId());
            assertEquals(projection.getClosingOpeningBalance(), decoded.getClosingOpeningBalance());
            assertEquals(status, decoded.getBudget().getStatus());
            assertEquals(projection.getBudget().getGeneration(), decoded.getBudget().getGeneration());
            assertEquals(projection.getBudget().getIdentity(), decoded.getBudget().getIdentity());
            assertEquals(projection.getBudget().getScannedPrefix(), decoded.getBudget().getScannedPrefix());
            assertEquals(projection.getBudget().getExpectedVolume(), decoded.getBudget().getExpectedVolume());
        }
    }

    /** 免费蓝图的完整预算表可以为空；默认层序必须具体化为 Y 升序。 */
    @Test
    public void emptyValidBudgetAndDefaultLayerArePersistable() throws Exception {
        Projection projection = new Projection(2L, "owner", "Owner", 0, 0, 0, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, QZBP, 0L);
        long generation = projection.beginBudget("free-blueprint", 8L);
        projection.advanceBudget(generation, 0L, 8L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.<MaterialIdentity, Long>emptyMap()));
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(LayerOrder.DEFAULT, decoded.getLayer());
        assertEquals(1, decoded.getLayer().getAxis());
        assertEquals(LayerOrder.Direction.ASCENDING, decoded.getLayer().getDirection());
        assertTrue(decoded.getManifest().isEmpty());
        assertEquals(BudgetStatus.VALID, decoded.getBudget().getStatus());
    }

    /** 真实旧布局不能被 v3 当作缺省新字段读入；原档仍占 id。 */
    @Test
    public void versionTwoFilesRemainInPlaceAndOccupyTheirIds() throws Exception {
        File world = temporaryDirectory();
        assertVersionRejectedInPlace(world, "5.qzproj", versionTwoFile(5L), 2);
        assertEquals(5L, ProjectionStore.highestOccupiedId(world));
        assertTrue(ProjectionStore.exists(world, 5L));
    }

    /** v3 没有库存责任段；它不能被当成"责任为空"的 v4 读入，原档仍占 id。 */
    @Test
    public void versionThreeFilesWithoutTheInventoryLedgerAreRejectedInPlace() throws Exception {
        File world = temporaryDirectory();
        assertVersionRejectedInPlace(world, "1.qzproj", versionThreeFile(), 3);
        assertTrue(ProjectionStore.exists(world, 1L));
    }

    /**
     * 把空责任段的 v4 存档剥成一份真实的 v3 文件：v3 与 v4 只差蓝图长度之前的责任段
     * （空段只有一个为 0 的条目数），去掉它并把版本号改回 3，其余字节原样。
     */
    private static byte[] versionThreeFile() throws Exception {
        byte[] encoded = ProjectionCodec.encode(sample());
        int ledgerAt = encoded.length - QZBP.length - 4 - 4;
        for (int index = ledgerAt; index < ledgerAt + 4; index++) {
            assertEquals("空责任段必须全零", 0, encoded[index]);
        }
        byte[] stripped = new byte[encoded.length - 4];
        System.arraycopy(encoded, 0, stripped, 0, ledgerAt);
        System.arraycopy(encoded, ledgerAt + 4, stripped, ledgerAt, encoded.length - ledgerAt - 4);
        stripped[4] = 3;
        return stripped;
    }

    /** 测试间共用真实 v2 文件，完全独立于 v3 写侧；不靠替换新版本头伪造旧档。 */
    public static byte[] versionTwoFile(long id) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeInt(0x515A504A);
        output.writeByte(2);
        output.writeLong(id);
        writeVersionZeroText(output, "owner");
        writeVersionZeroText(output, "Owner");
        output.writeInt(0);
        output.writeInt(7);
        output.writeInt(64);
        output.writeInt(-3);
        output.writeByte(1);
        for (int value : new int[] { 7, 64, -3, 2, 4, 2 }) {
            output.writeInt(value);
        }
        output.write(OrthogonalTransform.identity().toByteArray());
        output.writeByte(1);
        output.writeByte(1);
        output.writeInt(1);
        output.writeInt(2);
        output.writeByte(PlacementMode.STRICT.getCode());
        output.writeByte(0);
        output.writeByte(0);
        output.writeLong(0L);
        output.writeLong(16L);
        output.writeLong(3L);
        output.writeLong(11L);
        // v2 有实际容器资产和材料清单，拒收不能假定旧档没有资产。
        for (long amount : new long[] { 7L, 16L }) {
            output.writeInt(1);
            writeVersionZeroText(output, "minecraft:stone");
            output.writeInt(0);
            output.writeByte(0);
            output.writeLong(amount);
        }
        output.writeInt(QZBP.length);
        output.write(QZBP);
        output.flush();
        return bytes.toByteArray();
    }

    /** 非法值必须从解码入口按损坏拒绝，不能只在 setter 层校验后声称文件安全。 */
    @Test
    public void codecRejectsInvalidV3ScalarsPrefixesAndTrailingBytes() throws Exception {
        byte[] encoded = ProjectionCodec.encode(assetSample());
        java.util.Map<String, Integer> offsets = fieldOffsets(encoded);
        for (String field : new String[] { "done", "total", "lastBatchId", "createdAt", "generation",
            "scannedPrefix", "expectedVolume", "lastSupplyRequestId", "lastBuildRequestId", "closingRequestId" }) {
            byte[] invalid = encoded.clone();
            java.nio.ByteBuffer.wrap(invalid).putLong(offsets.get(field).intValue(), -1L);
            assertThrows(field, IOException.class, () -> ProjectionCodec.decode(invalid));
        }
        for (String field : new String[] { "axis", "direction", "state", "budgetStatus", "buildAccepted" }) {
            byte[] invalid = encoded.clone();
            invalid[offsets.get(field).intValue()] = (byte) 127;
            assertThrows(field, IOException.class, () -> ProjectionCodec.decode(invalid));
        }
        byte[] invalidUtf8 = encoded.clone();
        invalidUtf8[offsets.get("closingRecipient").intValue() + 2] = (byte) 0xFF;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(invalidUtf8));
        byte[] beyondVolume = encoded.clone();
        java.nio.ByteBuffer.wrap(beyondVolume).putLong(offsets.get("scannedPrefix").intValue(), 101L);
        assertThrows(IOException.class, () -> ProjectionCodec.decode(beyondVolume));
        byte[] unscannedContributions = encoded.clone();
        java.nio.ByteBuffer.wrap(unscannedContributions).putLong(offsets.get("scannedPrefix").intValue(), 0L);
        assertThrows(IOException.class, () -> ProjectionCodec.decode(unscannedContributions));
        unscannedContributions[offsets.get("budgetStatus").intValue()] = 3;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(unscannedContributions));
        byte[] falseComplete = encoded.clone();
        falseComplete[offsets.get("budgetStatus").intValue()] = 2;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(falseComplete));
        byte[] falseUnknown = encoded.clone();
        falseUnknown[offsets.get("budgetStatus").intValue()] = 0;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(falseUnknown));
        byte[] missingResponsibility = encoded.clone();
        java.nio.ByteBuffer.wrap(missingResponsibility).putLong(offsets.get("closingRequestId").intValue(), 0L);
        assertThrows(IOException.class, () -> ProjectionCodec.decode(missingResponsibility));
        byte[] invalidRecipient = encoded.clone();
        invalidRecipient[offsets.get("closingRecipient").intValue() + 2] = 'x';
        assertThrows(IOException.class, () -> ProjectionCodec.decode(invalidRecipient));
        byte[] unboundResponsibility = encoded.clone();
        unboundResponsibility[offsets.get("state").intValue()] = 0;
        assertThrows(IOException.class, () -> ProjectionCodec.decode(unboundResponsibility));
        assertThrows(IOException.class, () -> ProjectionCodec.decode(java.util.Arrays.copyOf(encoded, encoded.length + 1)));
    }

    /** P1/P2 曾合法产生 UNKNOWN 加旧尾扫表；仍读入，首次新代再清空，不能隔离旧资产。 */
    @Test
    public void unknownLegacyManifestIsReadableButNeverMixedIntoANewGeneration() throws Exception {
        byte[] encoded = ProjectionCodec.encode(assetSample());
        java.util.Map<String, Integer> offsets = fieldOffsets(encoded);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        bytes.write(encoded, 0, offsets.get("budgetStatus").intValue());
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeByte(0);
        output.writeLong(0L);
        output.writeShort(0);
        output.writeLong(0L);
        output.writeLong(0L);
        int tail = offsets.get("supplied").intValue();
        output.write(encoded, tail, encoded.length - tail);
        Projection decoded = ProjectionCodec.decode(bytes.toByteArray());
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        assertEquals(BudgetStatus.UNKNOWN, decoded.getBudget().getStatus());
        assertEquals(60L, decoded.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(stone)));
        assertEquals(40L, decoded.getBuffer().amountOf(stone));
        decoded.beginBudget("fresh", 100L);
        assertTrue(decoded.getManifest().isEmpty());
        assertEquals(40L, decoded.getBuffer().amountOf(stone));
    }

    /** 四张材料表都必须拒绝重复身份与非正数量，不能覆盖或累加损坏账目。 */
    @Test
    public void everyMaterialTableRejectsDuplicatesAndNonPositiveAmounts() throws Exception {
        byte[] encoded = ProjectionCodec.encode(assetSample());
        java.util.Map<String, Integer> offsets = fieldOffsets(encoded);
        for (String table : new String[] { "buffer", "manifest", "supplied", "opening" }) {
            int countAt = offsets.get(table).intValue();
            int end = offsets.get(table + "End").intValue();
            for (int count : new int[] { -1, 8193 }) {
                byte[] invalid = encoded.clone();
                java.nio.ByteBuffer.wrap(invalid).putInt(countAt, count);
                assertThrows(table, IOException.class, () -> ProjectionCodec.decode(invalid));
            }
            int entryAt = countAt + 4;
            int entryLength = end - entryAt;
            byte[] duplicate = new byte[encoded.length + entryLength];
            System.arraycopy(encoded, 0, duplicate, 0, end);
            System.arraycopy(encoded, entryAt, duplicate, end, entryLength);
            System.arraycopy(encoded, end, duplicate, end + entryLength, encoded.length - end);
            java.nio.ByteBuffer.wrap(duplicate).putInt(countAt, 2);
            assertThrows(table, IOException.class, () -> ProjectionCodec.decode(duplicate));
            for (long amount : new long[] { 0L, -1L }) {
                byte[] invalid = encoded.clone();
                java.nio.ByteBuffer.wrap(invalid).putLong(end - 8, amount);
                assertThrows(table, IOException.class, () -> ProjectionCodec.decode(invalid));
            }
        }
    }

    /** 删除态保留编码空位，不能把旧码读成其他合法状态。 */
    @Test
    public void persistedStateCodesAreNeverRenumbered() throws Exception {
        ProjectionState[] states = { ProjectionState.MARKED, ProjectionState.BUILDING, ProjectionState.COMPLETE,
            ProjectionState.SUPPLYING, ProjectionState.CLOSING };
        int[] codes = { 0, 1, 2, 5, 6 };
        for (int i = 0; i < states.length; i++) {
            assertEquals(states[i], ProjectionCodec.stateOf(codes[i]));
            assertEquals(codes[i], ProjectionCodec.stateCode(states[i]));
        }
        assertThrows(IOException.class, () -> ProjectionCodec.stateOf(3));
        assertThrows(IOException.class, () -> ProjectionCodec.stateOf(4));
    }

    private static Projection assetSample() {
        Projection projection = sample();
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        projection.getBuffer().deposit(stone, 40L);
        long generation = projection.beginBudget("identity", 100L);
        projection.advanceBudget(generation, 0L, 12L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(java.util.Collections.singletonMap(stone, 60L)));
        projection.setSuppliedTotals(java.util.Collections.singletonMap(stone, Long.valueOf(80L)));
        projection.setClosing("00000000-0000-0000-0000-0000000000bb", 5L,
            java.util.Collections.singletonMap(stone, Long.valueOf(40L)));
        projection.setState(ProjectionState.CLOSING);
        return projection;
    }

    /** REMOVE 水位独立于 BUILD，随投影落盘恢复，不能在重启后重新受理同一请求。 */
    @Test
    public void codecPreservesIndependentRemoveRequestWatermark() throws Exception {
        Projection projection = assetSample();
        projection.setLastBuildRequestId(7L);
        projection.setLastRemoveRequestId(23L);
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(7L, decoded.getLastBuildRequestId());
        assertEquals(23L, decoded.getLastRemoveRequestId());
        assertThrows(IllegalArgumentException.class, () -> projection.setLastRemoveRequestId(-1L));
    }

    /** 按字段解析位置，变异测试不依赖样本字符串长度或手算偏移。 */
    private static java.util.Map<String, Integer> fieldOffsets(byte[] encoded) throws Exception {
        java.util.Map<String, Integer> offsets = new java.util.LinkedHashMap<String, Integer>();
        java.io.DataInputStream input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(encoded));
        input.skipBytes(4 + 1 + 8);
        skipText(input);
        skipText(input);
        input.skipBytes(4 * 4 + 1 + 6 * 4 + 9);
        for (String field : new String[] { "axis", "direction", "mode", "force", "state" }) {
            offsets.put(field, Integer.valueOf(encoded.length - input.available()));
            input.readByte();
        }
        for (String field : new String[] { "done", "total", "lastBatchId", "createdAt" }) {
            offsets.put(field, Integer.valueOf(encoded.length - input.available()));
            input.readLong();
        }
        locateTable(encoded, input, offsets, "buffer");
        locateTable(encoded, input, offsets, "manifest");
        offsets.put("budgetStatus", Integer.valueOf(encoded.length - input.available()));
        input.readByte();
        offsets.put("generation", Integer.valueOf(encoded.length - input.available()));
        input.readLong();
        skipText(input);
        for (String field : new String[] { "scannedPrefix", "expectedVolume" }) {
            offsets.put(field, Integer.valueOf(encoded.length - input.available()));
            input.readLong();
        }
        locateTable(encoded, input, offsets, "supplied");
        for (String field : new String[] { "lastSupplyRequestId", "lastBuildRequestId", "lastRemoveRequestId" }) {
            offsets.put(field, Integer.valueOf(encoded.length - input.available()));
            input.readLong();
        }
        offsets.put("buildAccepted", Integer.valueOf(encoded.length - input.available()));
        input.readByte();
        offsets.put("closingRecipient", Integer.valueOf(encoded.length - input.available()));
        skipText(input);
        offsets.put("closingRequestId", Integer.valueOf(encoded.length - input.available()));
        input.readLong();
        locateTable(encoded, input, offsets, "opening");
        return offsets;
    }

    private static void locateTable(byte[] encoded, java.io.DataInputStream input,
        java.util.Map<String, Integer> offsets, String table) throws Exception {
        offsets.put(table, Integer.valueOf(encoded.length - input.available()));
        int count = input.readInt();
        for (int index = 0; index < count; index++) {
            if ("manifest".equals(table)) input.readUnsignedByte();
            input.skipBytes(input.readInt());
            if ("manifest".equals(table)) {
                int components = input.readInt();
                for (int n = 0; n < components; n++) skipText(input);
            }
            input.readLong();
        }
        offsets.put(table + "End", Integer.valueOf(encoded.length - input.available()));
    }

    private static void skipText(java.io.DataInputStream input) throws Exception {
        input.skipBytes(input.readUnsignedShort());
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

    /** 文件名必须能占用真实 id，且当前版本正文 id 必须与之相符，避免下一次保存越档覆盖。 */
    @Test
    public void storeQuarantinesFilesWhoseNameDoesNotMatchIdentity() throws Exception {
        File world = temporaryDirectory();
        Path directory = ProjectionStore.directoryOf(world);
        Files.createDirectories(directory);
        Path wrongId = directory.resolve("2.qzproj");
        Path invalidName = directory.resolve("foo.qzproj");
        Files.write(wrongId, ProjectionCodec.encode(sample()));
        Files.write(invalidName, versionTwoFile(5L));
        assertTrue(ProjectionStore.loadAll(world).isEmpty());
        assertFalse(Files.exists(wrongId));
        assertFalse(Files.exists(invalidName));
        assertTrue(hasQuarantinedFile(directory));
    }

    /** 目录不存在时读回空表（服务端还没建过投影），不抛也不刷错误。 */
    @Test
    public void storeReturnsEmptyWhenNothingWasSaved() throws Exception {
        File world = temporaryDirectory();
        assertTrue(ProjectionStore.loadAll(world).isEmpty());
        assertTrue(ProjectionStore.loadAll(null).isEmpty());
    }

    /**
     * <b>被拒版本的文件仍占用它的 id（Q11，阻断级）。</b>
     *
     * <p>H5 拒档留在原路径却不进"成功加载"集合；若新 id 只由成功加载的投影推算，新建的同 id 投影会以
     * {@code REPLACE_EXISTING} 覆盖那份承诺不动的存档。占用判据只看文件名：{@code <数字>.qzproj} 计入，
     * {@code foo.qzproj}（非数字）、{@code <id>.qzproj.broken-*}（隔离件）与 {@code <id>.qzproj.tmp}
     * （残留临时件）都不计入——隔离后原路径已空出，id 可安全复用。</p>
     */
    @Test
    public void storeCountsEveryProjectionFileNameAsOccupied() throws Exception {
        File world = temporaryDirectory();
        Path directory = ProjectionStore.directoryOf(world);
        Files.createDirectories(directory);
        // 被拒版本的旧档：内容一个字节都不合法，但文件名仍占着 id 7
        Files.write(directory.resolve("7.qzproj"), versionZeroFile());
        // 非数字前缀：按损坏类处理，不计入占用
        Files.write(directory.resolve("foo.qzproj"), new byte[] { 1, 2, 3 });
        // 隔离件与残留临时件都不以 .qzproj 结尾，不计入
        Files.write(directory.resolve("9.qzproj.tmp"), new byte[] { 1, 2, 3 });
        Files.write(directory.resolve("10.qzproj.broken-20240101-000000"), new byte[] { 1, 2, 3 });

        assertEquals("只有 7.qzproj 是合法名", 1, ProjectionStore.occupiedIds(world).size());
        assertTrue(ProjectionStore.occupiedIds(world).contains(Long.valueOf(7L)));
        assertEquals("highest 必须取到被拒档的 id", 7L, ProjectionStore.highestOccupiedId(world));
        assertTrue("分配 id 的路径兜底必须能看见被拒档", ProjectionStore.exists(world, 7L));
        assertFalse(ProjectionStore.exists(world, 8L));
        assertTrue("没有世界目录时占用集为空", ProjectionStore.occupiedIds(null).isEmpty());
        assertEquals(0L, ProjectionStore.highestOccupiedId(null));
        assertFalse(ProjectionStore.exists(null, 1L));
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 走一遍旧格式的完整拒绝链：写入 {@code <文件名>}、装载，断言不加载、原路径字节保留、无隔离件，
     * 且日志含 id / 实际版本 / 当前支持版本 / 处置指引。v0、v1 与 v2 共用同一拒收断言。
     */
    private static void assertVersionRejectedInPlace(
        File world, String fileName, byte[] bytes, int expectedVersion) throws Exception {
        UnsupportedProjectionVersionException rejected = assertThrows(
            UnsupportedProjectionVersionException.class, () -> ProjectionCodec.decode(bytes));
        assertEquals("特有异常必须携带文件里读到的实际版本", expectedVersion, rejected.getActualVersion());
        assertEquals("特有异常必须携带当前支持的版本", 4, rejected.getSupportedVersion());

        Path directory = ProjectionStore.directoryOf(world);
        Files.createDirectories(directory);
        Path file = directory.resolve(fileName);
        Files.write(file, bytes);

        List<Projection> loaded;
        CapturedWarnings warnings = CapturedWarnings.attach();
        try {
            loaded = ProjectionStore.loadAll(world);
        } finally {
            warnings.detach();
        }

        assertTrue("被拒版本的文件不得进入投影表", loaded.isEmpty());
        assertTrue("被拒版本的文件必须保留原路径（不改名、不隔离）", Files.exists(file));
        assertArrayEquals("被拒版本的文件字节必须一个都不少", bytes, Files.readAllBytes(file));
        assertFalse("版本不符不是损坏，不得产生 .broken- 隔离件", hasQuarantinedFile(directory));

        String perFile = firstMessageContaining(warnings.messages, "was NOT loaded");
        assertTrue("WARN 必须报出投影 id（文件名）：" + perFile, perFile.contains(fileName));
        assertTrue("WARN 必须报出实际版本：" + perFile, perFile.contains("version " + expectedVersion));
        assertTrue("WARN 必须报出当前支持版本：" + perFile,
            perFile.contains("version " + rejected.getSupportedVersion()));
        assertTrue("WARN 必须自带可操作处置指引：" + perFile,
            perFile.contains("move it out of the projections directory"));
        String summary = firstMessageContaining(warnings.messages, "Refused 1 blueprint projection file");
        assertTrue("汇总拒绝记录必须能对应到文件：" + summary, summary.contains(fileName));
        assertTrue("汇总拒绝记录必须带版本：" + summary, summary.contains("version " + expectedVersion));
    }

    private static boolean hasQuarantinedFile(Path directory) throws IOException {
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path path : stream) {
                if (path.getFileName().toString().contains(".broken-")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String firstMessageContaining(List<String> messages, String needle) {
        for (String message : messages) {
            if (message.contains(needle)) {
                return message;
            }
        }
        throw new AssertionError("没有找到包含「" + needle + "」的日志：" + messages);
    }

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
            new LayerOrder(1, LayerOrder.Direction.DESCENDING),
            PlacementMode.STRICT,
            true,
            QZBP.clone(),
            123456789L);
    }

    /** 带世界范围的样本：与 {@link #sample()} 的锚点一致。 */
    private static Projection sampleWithBounds() {
        Projection projection = sample();
        projection.setBounds(RegionBounds.at(10, 64, -20, 4, 6, 3));
        return projection;
    }

    private static File temporaryDirectory() throws Exception {
        return Files.createTempDirectory("projection-model").toFile();
    }

    /**
     * 抓 {@code qz_architect} 这一个 logger 的 WARN 消息（log4j2，本仓日志实现）。
     *
     * <p>与 {@code ChunkSupplyTest} 的同名夹具同一条理由：只挂一个内存 Appender 并在 finally 里摘掉，
     * logger 是进程级单例，夹具必须自己保证不污染其它用例。</p>
     */
    private static final class CapturedWarnings extends org.apache.logging.log4j.core.appender.AbstractAppender {

        private final List<String> messages = new ArrayList<String>();

        private CapturedWarnings() {
            super("qz-test-capture", null, null);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            messages.add(event.getMessage().getFormattedMessage());
        }

        private static CapturedWarnings attach() {
            CapturedWarnings appender = new CapturedWarnings();
            appender.start();
            coreLogger().addAppender(appender);
            return appender;
        }

        private void detach() {
            coreLogger().removeAppender(this);
            stop();
        }

        private static org.apache.logging.log4j.core.Logger coreLogger() {
            return (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager
                .getLogger(club.heiqi.qz_architect.QzArchitect.MODID);
        }
    }
}
