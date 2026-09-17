package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.profiler.Profiler;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

/**
 * 核侧不变量（扩展点接进 {@code MinecraftTileEntityDataAdapter} 之后必须仍然成立）：
 *
 * <ol>
 *   <li><b>无贡献者时逐位等于原版行为</b>——接入扩展点本身不得改变任何既有语义；</li>
 *   <li><b>限额先于插件</b>——字节上限与嵌套深度是对不可信输入的裁决，插件看不到超限输入，
 *       也就无法"绕过预算"；</li>
 *   <li><b>实体 id 不变</b>——payload 的 id 决定它是谁，采集侧改 id 直接拒绝；</li>
 *   <li><b>插件只在 NBT 层</b>——拿到的是已解析的 compound，返回值被用作规范形态，null 一律拒绝。</li>
 * </ol>
 *
 * <p><b>本类覆盖到哪</b>：{@code capture} 走 {@link StubWorld}（只实现 {@code World} 的三个抽象方法
 * 加两个方块实体槽位方法）跑真实路径；"坐标由核心在解析之后写入"这条不变量也已由
 * {@code rCoreWritesTargetCoordinatesAfterPluginProcessing} 在纯 JVM 下钉住。</p>
 *
 * <p><b>本类仍不覆盖</b>：{@code matches} 与 FINALIZE 全流程、真实世界下的区块前置与坐标映射
 * （桩的 {@code getTileEntity} 忽略坐标）、以及插件钩子在真实整合包数据上的行为。这些只能实机验证，
 * 如实登记，不用"读代码看起来对"冒充验证。</p>
 */
public class MinecraftTileEntityDataAdapterTest {

    private static final MinecraftTileEntityDataAdapter ADAPTER = new MinecraftTileEntityDataAdapter();

    /**
     * 本类一律走<b>显式限额</b>重载：运行态限额是进程级静态量，同一 JVM 里其它用例会改它
     * （{@code ServerPlacementConfigTest} 就在收紧 {@code maxDecompressedTileEntityPayloadBytes}），
     * 用它做断言会把本类变成"看执行顺序才过"的用例。运行态读取本身由
     * {@code ServerPlacementConfigTest} 专门覆盖，不在这里重复。
     */
    private static final int LIMIT_DEPTH = 16;

    private static final int LIMIT_BYTES = 1024 * 1024;

    /**
     * 固定限额实例：采集与变换方向的判据都用它 ⇒ 这些用例不依赖进程级运行态（同 JVM 的其它用例会改它）。
     * 顺带固定住「固定限额实例在采集方向同样生效」这条构造契约（此前采集侧直接读运行态，与契约相反）。
     */
    private static final MinecraftTileEntityDataAdapter FIXED = new MinecraftTileEntityDataAdapter(16, 4096);

    @Test
    public void aWithoutContributorTheBehaviourIsUnchanged() throws IOException {
        NBTTagCompound captured = sample("test:te_plain");
        assertSame("无人接管时采集侧必须原样返回，不做任何字段级加工",
            captured, MinecraftTileEntityDataAdapter.applyCaptureCodec(captured));

        NBTTagCompound canonical = MinecraftTileEntityDataAdapter.canonical(sample("test:te_plain"));
        assertEquals(7, canonical.getInteger("Payload"));
        ADAPTER.validate(new TileEntityData(payload(sample("test:te_plain"))), LIMIT_DEPTH, LIMIT_BYTES);
    }

    @Test
    public void bCaptureHookSeesTheEntityAndKeepsIdentity() throws IOException {
        TileEntityCodecs.register(Collections.singletonList("test:te_capture"),
            new RecordingCodec("test:te-capture-plugin", true, false));

        NBTTagCompound processed = MinecraftTileEntityDataAdapter.applyCaptureCodec(sample("test:te_capture"));
        assertEquals("test:te_capture", processed.getString("id"));
        assertEquals("插件写入的字段必须留下", 1, processed.getInteger("Normalized"));
    }

    @Test
    public void cCaptureHookMustNotChangeTheEntityId() {
        TileEntityCodecs.register(Collections.singletonList("test:te_rename"),
            new IdentityChangingCodec("test:te-rename-plugin"));

        IOException failure = assertThrows(IOException.class,
            () -> MinecraftTileEntityDataAdapter.applyCaptureCodec(sample("test:te_rename")));
        assertTrue("报错要点出实体身份被篡改：" + failure.getMessage(),
            failure.getMessage().contains("changed the entity id"));
    }

    @Test
    public void dCaptureHookReturningNullIsRejected() {
        TileEntityCodecs.register(Collections.singletonList("test:te_null_capture"),
            new RecordingCodec("test:te-null-plugin", false, false));

        IOException failure = assertThrows(IOException.class,
            () -> MinecraftTileEntityDataAdapter.applyCaptureCodec(sample("test:te_null_capture")));
        assertTrue(failure.getMessage().contains("returned null from onCapture"));
    }

    @Test
    public void eApplyHookDefinesTheCanonicalForm() throws IOException {
        TileEntityCodecs.register(Collections.singletonList("test:te_apply"),
            new MigratingCodec("test:te-migrate-plugin"));

        NBTTagCompound canonical = MinecraftTileEntityDataAdapter.canonical(sample("test:te_apply"));
        assertEquals("旧字段迁到新字段", 7, canonical.getInteger("PayloadV2"));
        assertTrue(canonical.hasKey("SchemaVersion"));
        assertEquals(2, canonical.getInteger("SchemaVersion"));
    }

    @Test
    public void fValidateGoesThroughTheApplyHook() {
        TileEntityCodecs.register(Collections.singletonList("test:te_reject"),
            new RejectingCodec("test:te-reject-plugin"));

        // 读入路径（validate）必须经过插件：插件拒绝 ⇒ 该 payload 不放行（fail-closed）
        IOException failure = assertThrows(IOException.class,
            () -> ADAPTER.validate(new TileEntityData(payload(sample("test:te_reject"))), LIMIT_DEPTH, LIMIT_BYTES));
        assertEquals("插件拒绝的原因必须原样报出", "rejected by plugin", failure.getMessage());
    }

    @Test
    public void gApplyHookReturningNullFailsTheReadPath() {
        TileEntityCodecs.register(Collections.singletonList("test:te_null_apply"),
            new RecordingCodec("test:te-null-apply-plugin", true, false));

        IOException failure = assertThrows(IOException.class,
            () -> ADAPTER.validate(new TileEntityData(payload(sample("test:te_null_apply"))), LIMIT_DEPTH, LIMIT_BYTES));
        assertTrue(failure.getMessage().contains("returned null from onApply"));
    }

    @Test
    public void hByteLimitIsEnforcedBeforeAnyHook() {
        RecordingCodec counter = new RecordingCodec("test:te-limited-plugin", true, true);
        TileEntityCodecs.register(Collections.singletonList("test:te_limited"), counter);

        NBTTagCompound oversized = sample("test:te_limited");
        oversized.setByteArray("Pad", new byte[256]);
        TileEntityData data = new TileEntityData(payload(oversized));

        assertThrows("超字节上限必须在解析之前就被拒：" + counter.invocations(),
            MalformedBlueprintException.class, () -> ADAPTER.validate(data, 8, 16));
        assertEquals("插件不得看到超限输入（限额不可外包）", 0, counter.invocations());
    }

    @Test
    public void iDepthLimitIsEnforcedBeforeAnyHook() {
        RecordingCodec counter = new RecordingCodec("test:te-deep-plugin", true, true);
        TileEntityCodecs.register(Collections.singletonList("test:te_deep"), counter);

        TileEntityData data = new TileEntityData(payload(deep("test:te_deep", 6)));

        assertThrows("超嵌套深度必须在解析之前就被拒：" + counter.invocations(),
            MalformedBlueprintException.class, () -> ADAPTER.validate(data, 2, 4096));
        assertEquals("插件不得看到超限输入（限额不可外包）", 0, counter.invocations());
    }

    @Test
    public void jPayloadWithoutEntityIdIsRejected() {
        NBTTagCompound anonymous = new NBTTagCompound();
        anonymous.setInteger("Payload", 1);

        assertThrows("没有实体 id 就无法判定协议与贡献者，必须拒",
            MalformedBlueprintException.class,
            () -> ADAPTER.validate(new TileEntityData(payload(anonymous)), LIMIT_DEPTH, LIMIT_BYTES));
        assertThrows(MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.applyCaptureCodec(anonymous));
    }

    /**
     * 采集侧限额：核心把 payload 落成蓝图之前必须按当下运行态限额裁决。
     *
     * <p>少了这一条，插件（或一个特别大的实体）能造出<b>本端读不回</b>的档案——独立审查实测过：
     * 插件产出 6 MB payload 被原样接受（当时采集侧没有任何上限判定）。</p>
     */
    @Test
    public void kOversizedPayloadIsRejectedBeforeStorage() throws IOException {
        NBTTagCompound huge = sample("test:te_huge");
        huge.setByteArray("Pad", new byte[5 * 1024 * 1024]);

        MalformedBlueprintException failure = assertThrows(
            "超限载荷必须在存储之前被拒（否则产出本端读不回的蓝图）",
            MalformedBlueprintException.class, () -> FIXED.encodeForStorage(huge));
        assertTrue("报错要说清是字节预算（两个键取较小者）：" + failure.getMessage(),
            failure.getMessage().contains("exceeds the payload byte limit")
                && failure.getMessage().contains("whichever is smaller"));

        assertTrue("同一判据不得误伤正常载荷",
            FIXED.encodeForStorage(sample("test:te_small")).getPayload().length > 0);
    }

    /** 插件产出同样过这条判据：扩展点不能成为绕过预算的通道。 */
    @Test
    public void lPluginProducedPayloadIsCheckedBeforeStorage() throws IOException {
        TileEntityCodecs.register(Collections.singletonList("test:te_inflate"),
            new InflatingCodec("test:te-inflate-plugin"));

        NBTTagCompound captured = MinecraftTileEntityDataAdapter.applyCaptureCodec(sample("test:te_inflate"));

        assertThrows("插件产出必须过同一条预算判据",
            MalformedBlueprintException.class, () -> FIXED.encodeForStorage(captured));
    }

    /** 深度判据同样在采集侧生效（小载荷、深嵌套：字节上限不会先触发）。 */
    @Test
    public void mDeepPayloadIsRejectedBeforeStorage() {
        NBTTagCompound deep = deep("test:te_deep_storage", 30);

        assertThrows(MalformedBlueprintException.class, () -> FIXED.encodeForStorage(deep));
    }

    /**
     * 采集<b>全路径</b>接线：{@code capture} 必须把载荷交给 {@code encodeForStorage}。
     *
     * <p>独立审查的变异实测指出过：把 {@code capture} 里那一行改回 {@code new TileEntityData(encode(...))}，
     * 当时全量用例全绿——判据本体有测试、<b>接线</b>没有。本用例用只实现 3 个抽象方法的 {@code World}
     * 桩 + 已映射的探针实体跑真实 {@code capture}（纯 JVM 可行）。</p>
     */
    @Test
    public void nCaptureGoesThroughTheBudgetCheckAndStripsCoordinates() throws IOException {
        ProbeTileEntity small = new ProbeTileEntity(8);
        TileEntityData captured = FIXED.capture(new StubWorld(small), 4, 5, 6);

        NBTTagCompound decoded = readNbt(captured.getPayload());
        assertEquals("实体 id 必须留在载荷里（否则读入端无法判定它是谁）",
            PROBE_ENTITY_ID, decoded.getString("id"));
        assertFalse("坐标由核心剥离：蓝图里的 TE 载荷不带目标格坐标", decoded.hasKey("x"));

        ProbeTileEntity big = new ProbeTileEntity(8192);
        assertThrows("超限实体必须在采集时就被拒（接线到 encodeForStorage）",
            MalformedBlueprintException.class, () -> FIXED.capture(new StubWorld(big), 0, 0, 0));
    }

    /**
     * 变换路径的<b>真实口径</b>：它复用 {@code decodeWithin}，因此插件读入期处理<b>会</b>被调用
     * （旧注释写"不过插件规范形态"，与实现相反，独立审查用注入探针纠正）。
     */
    @Test
    public void oTransformAppliesPluginMigrationToTheProducedPayload() throws IOException {
        TileEntityData transformed =
            MinecraftTileEntityDataAdapter.transformSkull(new TileEntityData(payload(markedSkull())), 0, 1);

        assertTrue("插件的迁移结果必须出现在变换产出里（证明这条路径确实过 canonical）",
            readNbt(transformed.getPayload()).hasKey("Marker"));
    }

    /** 变换产出同样过预算：否则插件能借变换路径造出本端读不回的 payload。 */
    @Test
    public void pTransformRejectsPayloadsPushedOverTheBudgetByPlugins() throws IOException {
        assertThrows("变换产出的 payload 必须过预算判据",
            MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.transformSkull(
                new TileEntityData(payload(inflatedSkull())), 0, 1));
    }

    /**
     * 写出侧字节预算是「wire / 存储上限」与「解压上限」的<b>较小者</b>。
     *
     * <p>只按解压上限判，会让 (1 MiB, 4 MiB] 区间「采得下、读不回」——独立审查用探针实测过
     * 1,052,710 字节：采集与 {@code validate} 都放行，落盘后读回被 QZBP 的 wire 上限拒绝。</p>
     */
    @Test
    public void qStorageBudgetIsTheSmallerOfWireAndDecompressedLimits() throws IOException {
        int wireLimit = ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        // 解压上限放到 8 MiB：这样"被拒"只可能来自 wire/存储上限
        MinecraftTileEntityDataAdapter generousDecode = new MinecraftTileEntityDataAdapter(16, 8 * 1024 * 1024);

        NBTTagCompound overWire = sample("test:te_over_wire");
        overWire.setByteArray("Pad", new byte[wireLimit + 4096]);
        assertThrows("超过 wire / 存储上限的载荷必须被拒（否则采得下、读不回）",
            MalformedBlueprintException.class, () -> generousDecode.encodeForStorage(overWire));

        NBTTagCompound withinWire = sample("test:te_within_wire");
        withinWire.setByteArray("Pad", new byte[Math.max(1, wireLimit / 2)]);
        TileEntityData accepted = generousDecode.encodeForStorage(withinWire);
        assertTrue("wire 上限内的载荷必须放行，且放行结果必须能被读回侧的同一上限接受（两侧口径钉在一起）",
            accepted.getPayload().length <= ServerPlacementConfig.decodePolicy().getMaxTileEntityPayloadBytes());
    }

    /**
     * 「坐标由核心在解析之后写入」——插件改写不了目标格。
     *
     * <p>这条不变量此前登记为「纯 JVM 无证据」；可写的 {@code World} 桩（覆盖
     * {@code setTileEntity} / {@code removeTileEntity}）加上自洽读写的探针实体后，它可以在纯 JVM 下
     * 被钉住。插件在 {@code onApply} 里把坐标写成 999，核心仍在解析之后按目标格写入。</p>
     *
     * <p>注意：插件写坏坐标会让随后的 {@code matches} 如实报"不一致"（该格判定失败），这是插件违反
     * 契约的后果；此处只断言核心写下的坐标不被插件左右。</p>
     */
    @Test
    public void rCoreWritesTargetCoordinatesAfterPluginProcessing() throws IOException {
        TileEntityCodecs.register(Collections.singletonList(PROBE_ENTITY_ID), new HijackingCodec("test:probe-hijack"));

        StubWorld world = new StubWorld(null);
        TileEntityData data = new TileEntityData(payload(probeNbt(8)));

        FIXED.apply(world, 7, 8, 9, data);

        TileEntity restored = world.getTileEntity(7, 8, 9);
        assertTrue("实体必须被真的创建出来", restored != null);
        assertEquals("插件把坐标写成 999，核心必须在解析之后按目标格重写 x", 7, restored.xCoord);
        assertEquals("y", 8, restored.yCoord);
        assertEquals("z", 9, restored.zCoord);
    }

    private static NBTTagCompound probeNbt(int padding) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", PROBE_ENTITY_ID);
        nbt.setByteArray("Pad", new byte[padding]);
        return nbt;
    }

    private static final String PROBE_ENTITY_ID = "qz_architect:test_probe_te";

    static {
        // 注意：下面两个注册是**整个测试 JVM** 的（进程级单例）——探针实体映射与头颅插件都常驻。
        // 插件只在载荷带 QzMigrate / QzInflate 触发字段时动手，故不会影响其它测试类；
        // 将来若有用例真的用这两个触发字段，需要先在这里协调。
        // writeToNBT 要求实体类已映射（未映射时原版直接抛 RuntimeException）
        TileEntity.addMapping(ProbeTileEntity.class, PROBE_ENTITY_ID);
        // 同一实体 id 上同优先级只允许一个贡献者（注册表 fail-fast），因此两个变换用例共用一个插件，
        // 按载荷里的触发字段区分行为
        TileEntityCodecs.register(Collections.singletonList("Skull"), new SkullTestCodec());
    }

    private static NBTTagCompound markedSkull() {
        return skullNbt(true, false);
    }

    private static NBTTagCompound inflatedSkull() {
        return skullNbt(false, true);
    }

    private static NBTTagCompound skullNbt(boolean migrate, boolean inflate) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Skull");
        nbt.setByte("SkullType", (byte) 1);
        nbt.setByte("Rot", (byte) 0);
        if (migrate) {
            nbt.setInteger("QzMigrate", 1);
        }
        if (inflate) {
            nbt.setInteger("QzInflate", 1);
        }
        return nbt;
    }

    private static NBTTagCompound readNbt(byte[] payload) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        return CompressedStreamTools.read(input);
    }

    private static NBTTagCompound sample(String entityId) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", entityId);
        nbt.setInteger("Payload", 7);
        return nbt;
    }

    private static NBTTagCompound deep(String entityId, int levels) {
        NBTTagCompound root = sample(entityId);
        NBTTagCompound current = root;
        for (int i = 0; i < levels; i++) {
            NBTTagCompound next = new NBTTagCompound();
            current.setTag("Nested", next);
            current = next;
        }
        return root;
    }

    private static byte[] payload(NBTTagCompound nbt) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            CompressedStreamTools.write(nbt, output);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError("测试构造 payload 失败", exception);
        }
    }

    /** 可配置插件：记录读入期调用次数，采集期可按需写字段或返回 null。 */
    private static final class RecordingCodec implements TileEntityCodec {

        private final String name;
        private final boolean captureAddsField;
        private final boolean applyAddsField;
        private int applyInvocations;

        private RecordingCodec(String name, boolean captureAddsField, boolean applyAddsField) {
            this.name = name;
            this.captureAddsField = captureAddsField;
            this.applyAddsField = applyAddsField;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            if (!captureAddsField) {
                return null;
            }
            nbt.setInteger("Normalized", 1);
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            applyInvocations++;
            if (!applyAddsField) {
                return null;
            }
            nbt.setInteger("Normalized", 1);
            return nbt;
        }

        private int invocations() {
            return applyInvocations;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** 读入期拒绝一切：用来证明 validate 确实经过插件（fail-closed）。 */
    private static final class RejectingCodec implements TileEntityCodec {

        private final String name;

        private RejectingCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) throws IOException {
            throw new IOException("rejected by plugin");
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** 采集期篡改实体 id：必须被核心拒绝。 */
    private static final class IdentityChangingCodec implements TileEntityCodec {

        private final String name;

        private IdentityChangingCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            nbt.setString("id", "test:te_somewhere_else");
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * 探针实体：原版 {@code writeToNBT} 写 id/x/y/z，本类再加一段可控大小的填充。
     *
     * <p>映射在静态块里做一次（原版 {@code writeToNBT} 对未映射的类直接抛异常）。</p>
     */
    public static final class ProbeTileEntity extends TileEntity {

        private int padding;

        /** 原版 {@code createAndLoadEntity} 需要无参构造。 */
        public ProbeTileEntity() {
            this(0);
        }

        ProbeTileEntity(int padding) {
            this.padding = padding;
        }

        @Override
        public void writeToNBT(NBTTagCompound compound) {
            super.writeToNBT(compound);
            compound.setByteArray("Pad", new byte[padding]);
        }

        @Override
        public void readFromNBT(NBTTagCompound compound) {
            super.readFromNBT(compound);
            // 读写自洽：apply 之后 matches 才能如实相等（否则探针会恒定判不一致）
            this.padding = compound.hasKey("Pad", 7) ? compound.getByteArray("Pad").length : 0;
        }
    }

    /**
     * 只实现 {@code World} 的三个抽象方法的桩：采集路径只需要"取到实体"。
     *
     * <p>用客户端侧构造器（它只填字段、造 WorldInfo），因此不需要保存处理器、区块提供者或 profiler。</p>
     */
    private static final class StubWorld extends World {

        private TileEntity tileEntity;

        private StubWorld(TileEntity tileEntity) {
            super(null, "qz_architect_test_world", (WorldProvider) null,
                new WorldSettings(0L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT),
                (Profiler) null);
            this.tileEntity = tileEntity;
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return tileEntity;
        }

        /** 覆盖方块实体槽位：绕开真实 World 的区块查询（桩没有区块）。 */
        @Override
        public void setTileEntity(int x, int y, int z, TileEntity entity) {
            this.tileEntity = entity;
        }

        @Override
        public void removeTileEntity(int x, int y, int z) {
            this.tileEntity = null;
        }

        @Override
        protected IChunkProvider createChunkProvider() {
            throw new UnsupportedOperationException("桩不支持区块");
        }

        @Override
        protected int func_152379_p() {
            return 0;
        }

        @Override
        public Entity getEntityByID(int id) {
            return null;
        }
    }

    /**
     * 头颅载荷的测试插件：<b>只在载荷带触发字段时才动手</b>。
     *
     * <p>注册按实体 id（{@code Skull}）索引且是进程级单例：不做条件判断就会连带影响同 JVM 其它测试类
     * 里的头颅载荷；两个变换用例（迁移被固化 / 产出超限被拒）因此共用一个实例。</p>
     */
    private static final class SkullTestCodec implements TileEntityCodec {

        @Override
        public String id() {
            return "test:skull-codec";
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            if (nbt.hasKey("QzMigrate")) {
                nbt.setInteger("Marker", 1);
            }
            if (nbt.hasKey("QzInflate")) {
                nbt.setByteArray("InflatedByPlugin", new byte[6 * 1024 * 1024]);
            }
            return nbt;
        }

        @Override
        public String toString() {
            return id();
        }
    }

    /** 违约插件：在 {@code onApply} 里改写目标坐标，用来验证"坐标由核心在解析之后写入"。 */
    private static final class HijackingCodec implements TileEntityCodec {

        private final String name;

        private HijackingCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            nbt.setInteger("x", 999);
            nbt.setInteger("y", 999);
            nbt.setInteger("z", 999);
            return nbt;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** 采集期把载荷吹大：用来验证"插件产出也要过预算判据"。 */
    private static final class InflatingCodec implements TileEntityCodec {

        private final String name;

        private InflatingCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            nbt.setByteArray("Inflated", new byte[5 * 1024 * 1024]);
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** 读入期迁移：旧字段名 → 新字段名 + 打版本戳（规范形态的定义）。 */
    private static final class MigratingCodec implements TileEntityCodec {

        private final String name;

        private MigratingCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) {
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) {
            if (nbt.hasKey("Payload")) {
                nbt.setInteger("PayloadV2", nbt.getInteger("Payload"));
                nbt.removeTag("Payload");
            }
            nbt.setInteger("SchemaVersion", 2);
            return nbt;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
