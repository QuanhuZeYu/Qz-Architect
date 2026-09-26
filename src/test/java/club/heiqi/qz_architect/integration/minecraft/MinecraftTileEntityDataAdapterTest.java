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
import java.lang.reflect.Field;
import java.util.Collections;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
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
 *       也就无法"绕过预算"；<b>两个方向的字节预算不是同一个数</b>：读入只按解码上限
 *       （{@code requireWithinDecodeLimit}），写出取运行态 wire / 存储上限与解码上限的较小者
 *       （{@code requireWithinStorageBudget}），报错各自点名。这对口径差由三条用例分工钉住：
 *       {@code p}（插件产出 8 MiB ⇒ 写出预算拒收）、{@code pp}（输入自带超限字节 ⇒ 读入层拒收）、
 *       {@code ss}（输入落在 (wire, decode] 区间 ⇒ 读入必须<b>放行</b>，这条才真正压住"读入阈值不许
 *       取两键较小者"）；</li>
 *   <li><b>实体 id 不变</b>——payload 的 id 决定它是谁，采集侧改 id 直接拒绝；</li>
 *   <li><b>插件只在 NBT 层</b>——拿到的是已解析的 compound，返回值被用作规范形态，null 一律拒绝。</li>
 * </ol>
 *
 * <p><b>本类覆盖到哪</b>：{@code capture} 走 {@link StubWorld}（只实现 {@code World} 的三个抽象方法
 * 加两个方块实体槽位方法）跑真实路径；"坐标由核心在解析之后写入"这条不变量也已由
 * {@code rCoreWritesTargetCoordinatesAfterPluginProcessing} 在纯 JVM 下钉住。</p>
 *
 * <p><b>写出预算与运行态的关系（读清再改）</b>：{@code FIXED} 只固定<b>解码</b>方向的限额；字节预算还会与
 * <b>运行态</b> wire / 存储上限取较小者（见 {@code storageByteBudget}），因此本类多处用例的前提是
 * 「运行态 wire / 存储上限 = 出厂默认 1 MiB、解码上限 = 出厂默认 4 MiB」。这两个值都是<b>进程级静态量</b>，
 * 同 JVM 里别的用例会改它们（{@code ServerPlacementConfigTest} 就在收紧），所以本类用
 * {@code @BeforeClass} 把三个键（wire / 解码 / 深度）<b>钉到出厂默认</b>、{@code @AfterClass} 原样还回——否则本类会变成
 * "看执行顺序才过"的用例（实测过一次：某轮里 wire 被别处改成 8 MiB，{@code pp} 的"读入期拒收"就变成了
 * 写出预算拒收）。{@code ee} 在这段窗口内<B>临时</B>改小运行态 wire 再断言预算随之变化——离了它，把
 * {@code storageByteBudget} 换成常量 1 MiB（恰好等于出厂默认）就没有针对性防线（独立审查的变异实测）。</p>
 *
 * <p><b>本类仍不覆盖</b>：{@code matches} 与 FINALIZE 全流程、真实世界下的区块前置与坐标映射
 * （桩的 {@code getTileEntity} 忽略坐标）、以及插件钩子在真实整合包数据上的行为。这些只能实机验证，
 * 如实登记，不用"读代码看起来对"冒充验证。</p>
 *
 * <p><b>已知的结构性覆盖空缺（"伪造型"变异）</b>：把<b>某一条路径</b>的比较移位 ±1、而报错文案仍打印
 * 真值这一类变异，在「相等边界」这一列的部分「判定点 × 入口 × 来源」组合上两代都存活；同族的
 * <b>自然变异</b>（阈值与文案一起漂移、共享判据改运算符、常量替换）则全部被杀。结论：
 * 「判据对『比较与文案分离』这一实现形状没有分辨力」，不是当前代码里可实现的缺陷。</p>
 *
 * <p><b>别在这里抄逐格清单</b>：本段前两版都列了逐格名单，第二版把已被 {@code hhh} / {@code ggg} 覆盖的
 * 格子也列了进去、格数还与字面不符（独立审查逐格实跑指出）——这类清单会随用例增加而过期，
 * 放在需要长期成立的代码注释里只会误导。逐格真源改放<b>工作站任务清单的批次条目</b>（按实跑结果维护）；
 * 本节只登记方法（怎么测出来的）与限定（它意味着什么）。按「测试从简」暂不补这些格子——
 * 补它们要在每个入口复制同一组断言；出现真实回归时再补。</p>
 */
public class MinecraftTileEntityDataAdapterTest {

    private static final MinecraftTileEntityDataAdapter ADAPTER = new MinecraftTileEntityDataAdapter();

    /** 出厂默认：运行态 wire / 存储上限。 */
    private static final long DEFAULT_WIRE_LIMIT = 1024 * 1024L;

    /** 出厂默认：解码上限。 */
    private static final long DEFAULT_DECODE_LIMIT = 4 * 1024 * 1024L;

    private static long entryWireLimit;

    private static long entryDecodeLimit;

    private static long entryDepthLimit;

    /**
     * 快照是否已完整取到。<b>取不到就绝不还原</b>——JUnit 在 {@code @BeforeClass} 抛异常后<b>仍会执行</b>
     * {@code @AfterClass}，若不设这道门，还原会把未初始化的 0 写进进程级运行态（独立审查实测：
     * 快照中途失败后 after = wire 正常 / decode 0，此后同 JVM 的解码判据全被 0 拒）。
     */
    private static boolean entryCaptured;

    /**
     * 进门把三个限额键（两个 payload 键 + {@code maxNbtDepth}）钉到出厂默认：本类的边界用例
     * 都建立在"wire=1 MiB、解码=4 MiB"上，而这两个是进程级静态量、同 JVM 别的用例会改。
     *
     * <p>不这么做就会出现"看执行顺序才过"的用例：某一轮里别处把运行态调到 8 MiB，{@code pp} 就沉默了。</p>
     */
    @BeforeClass
    public static void pinRuntimePayloadLimits() throws Exception {
        // 先把三个键都取到再钉：任何一个取失败都不留下"半个快照"，@AfterClass 也不会去还原半份状态
        long wire = runtimeLongField("maxTileEntityPayloadBytes");
        long decode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        long depth = runtimeNumberField("maxNbtDepth").longValue();
        entryWireLimit = wire;
        entryDecodeLimit = decode;
        entryDepthLimit = depth;
        entryCaptured = true;
        setRuntimeLongField("maxTileEntityPayloadBytes", DEFAULT_WIRE_LIMIT);
        setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", DEFAULT_DECODE_LIMIT);
        setRuntimeNumberField("maxNbtDepth", ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH);
    }

    /**
     * 每个方法之后核对：运行态三个键必须仍在本类钉住的出厂默认上。
     *
     * <p>为什么要有它：{@code ee} / {@code rr} 会临时改运行态并在 {@code finally} 里还原，但"还原了没有"
     * 此前<b>没有防线</b>——独立审查的变异实测：把 {@code rr} 的 finally 整段删掉，全量用例仍然全绿
     * （污染只在本类内可见，最终由 {@code @AfterClass} 兜回）。逐方法核对能在<b>出事的那个用例</b>上失败，
     * 而不是等整类跑完才发现状态早就脏了。</p>
     */
    @After
    public void runtimePayloadLimitsStayPinnedBetweenMethods() throws Exception {
        assertEquals("上一个用例把运行态 wire 键改脏了（必须在 finally 里还原）",
            DEFAULT_WIRE_LIMIT, runtimeWireLimit());
        assertEquals("上一个用例把运行态解码键改脏了（必须在 finally 里还原）",
            DEFAULT_DECODE_LIMIT, runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
        assertEquals("上一个用例把运行态深度键改脏了（必须在 finally 里还原）",
            ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH, runtimeNumberField("maxNbtDepth").longValue());
    }

    /** 出门把三个键原样还回（不动别的键，也不假设进门时它们就是出厂默认）。 */
    @AfterClass
    public static void restoreRuntimePayloadLimits() throws Exception {
        if (!entryCaptured) {
            // 快照没取全：什么都不写。写"半份快照"比不还原更糟——会把 0 这类未初始化值灌进运行态
            return;
        }
        setRuntimeLongField("maxTileEntityPayloadBytes", entryWireLimit);
        setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", entryDecodeLimit);
        setRuntimeNumberField("maxNbtDepth", entryDepthLimit);
    }

    /**
     * 本类一律走<b>显式限额</b>重载：运行态限额是进程级静态量，同一 JVM 里其它用例会改它
     * （{@code ServerPlacementConfigTest} 就在收紧 {@code maxDecompressedTileEntityPayloadBytes}），
     * 用它做断言会把本类变成"看执行顺序才过"的用例。运行态读取本身由
     * {@code ServerPlacementConfigTest} 专门覆盖，不在这里重复。
     */
    private static final int LIMIT_DEPTH = 16;

    private static final int LIMIT_BYTES = 1024 * 1024;

    /**
     * 固定限额实例：<b>解码</b>方向（深度 + 字节）的判据用它 ⇒ 这些用例不依赖运行态的两个解码键
     * （同 JVM 的其它用例会改它们）。顺带固定住「固定限额实例在采集方向同样生效」这条构造契约
     * （此前采集侧直接读运行态，与契约相反）。
     *
     * <p><b>但字节预算不是纯实例值</b>：{@code min(运行态 wire 上限, 4096)}，见类注释。因此本类的隐含前提是
     * 「运行态 wire 上限 &gt; 4096」（出厂默认 1 MiB），由 {@code ee} 显式取证。</p>
     */
    private static final MinecraftTileEntityDataAdapter FIXED = new MinecraftTileEntityDataAdapter(16, 4096);

    @Test
    public void aWithoutContributorTheBehaviourIsUnchanged() throws IOException {
        NBTTagCompound captured = sample("test:te_plain");
        assertSame("无人接管时采集侧必须原样返回，不做任何字段级加工",
            captured, MinecraftTileEntityDataAdapter.applyCaptureCodec(captured));

        NBTTagCompound canonical = MinecraftTileEntityDataAdapter.canonical(sample("test:te_plain"));
        assertEquals(7, canonical.getInteger("Payload"));
        ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(sample("test:te_plain"))), LIMIT_DEPTH, LIMIT_BYTES);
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
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(sample("test:te_reject"))), LIMIT_DEPTH, LIMIT_BYTES));
        assertEquals("插件拒绝的原因必须原样报出", "rejected by plugin", failure.getMessage());
    }

    @Test
    public void gApplyHookReturningNullFailsTheReadPath() {
        TileEntityCodecs.register(Collections.singletonList("test:te_null_apply"),
            new RecordingCodec("test:te-null-apply-plugin", true, false));

        IOException failure = assertThrows(IOException.class,
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(sample("test:te_null_apply"))), LIMIT_DEPTH, LIMIT_BYTES));
        assertTrue(failure.getMessage().contains("returned null from onApply"));
    }

    @Test
    public void hByteLimitIsEnforcedBeforeAnyHook() {
        RecordingCodec counter = new RecordingCodec("test:te-limited-plugin", true, true);
        TileEntityCodecs.register(Collections.singletonList("test:te_limited"), counter);

        NBTTagCompound oversized = sample("test:te_limited");
        oversized.setByteArray("Pad", new byte[256]);
        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(oversized));

        assertThrows("超字节上限必须在解析之前就被拒：" + counter.invocations(),
            MalformedBlueprintException.class, () -> ADAPTER.validate(data, 8, 16));
        assertEquals("插件不得看到超限输入（限额不可外包）", 0, counter.invocations());
    }

    @Test
    public void iDepthLimitIsEnforcedBeforeAnyHook() {
        RecordingCodec counter = new RecordingCodec("test:te-deep-plugin", true, true);
        TileEntityCodecs.register(Collections.singletonList("test:te_deep"), counter);

        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deep("test:te_deep", 6)));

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
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(anonymous)), LIMIT_DEPTH, LIMIT_BYTES));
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
        // FIXED 的解码上限是 4096，低于运行态 wire 键 ⇒ 被绑住的是构造器给的那个值，报错必须点名它
        assertTrue("报错要说清是写出侧的字节预算，并点名被谁绑住：" + failure.getMessage(),
            failure.getMessage().contains("payload byte limit of 4096")
                && failure.getMessage().contains("bound by the adapter's fixed decode limit"));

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
     * <p>独立审查的变异实测指出过：把 {@code capture} 里那一行改回 {@code new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, encode(...))}，
     * 当时全量用例全绿——判据本体有测试、<b>接线</b>没有。本用例用只实现 3 个抽象方法的 {@code World}
     * 桩 + 已映射的探针实体跑真实 {@code capture}（纯 JVM 可行）。</p>
     */
    @Test
    public void nCaptureGoesThroughTheBudgetCheckAndStripsCoordinates() throws IOException {
        ProbeTileEntity small = new ProbeTileEntity(8);
        ComponentData captured = FIXED.capture(new StubWorld(small), 4, 5, 6);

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
        ComponentData transformed =
            MinecraftTileEntityDataAdapter.transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(markedSkull())), 0, 1);

        assertTrue("插件的迁移结果必须出现在变换产出里（证明这条路径确实过 canonical）",
            readNbt(transformed.getPayload()).hasKey("Marker"));
    }

    /**
     * 变换产出同样过<b>写出侧深度</b>：插件把产出加深到超过上限时，静态路径必须按来源报错。
     *
     * <p>为什么单列：读入侧的深度判据只看<b>入参</b>（触发字段本身很浅），所以"产出被加深"这件事只有
     * 写出侧能拦；而写出侧深度来源在静态路径上此前没有任何用例（独立审查的变异实测：把那条消息的
     * 来源改成 "the server limit of N"，全量 301 用例<b>存活</b>）。</p>
     */
    @Test
    public void ooTransformRejectsPluginDeepenedOutputAndNamesTheRuntimeKey() throws IOException {
        MalformedBlueprintException failure = assertThrows("变换产出超过深度上限必须被拒",
            MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.transformSkull(
                // 深度按当前运行态限额构造（默认已提到 512）：写死层数会在限额变动后静默失去意义
                new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(skullNbt(ServerPlacementConfig.getMaxNbtDepth() + 6))), 0, 1));
        assertTrue("静态路径的深度来源必须是运行态键、且以判据段结尾：" + failure.getMessage(),
            failure.getMessage().trim().endsWith(
                "exceeds the depth limit of " + ServerPlacementConfig.getMaxNbtDepth()
                    + " (bound by maxNbtDepth (" + ServerPlacementConfig.getMaxNbtDepth() + "))"
                    + "; lower that limit to tighten it or shrink the blueprint"));
    }

    /**
     * 静态路径的<b>读入侧深度</b>：同一趟 {@code decodeWithin} 调用里，深度判据也要按来源报错。
     *
     * <p>为什么单列：读入侧深度与写出侧深度的消息文本<b>完全一样</b>，所以 {@code oo}（写出侧）无法证明
     * 读入侧那行也对——独立审查的变异实测：把静态路径读入侧深度来源改成 "the server limit of N"，
     * 全类 26 用例<b>存活</b>。这里用一份"入参自带深嵌套"的载荷把读入侧那一行单独压住。</p>
     *
     * <p><b>走"提前返回"支才叫单独压住</b>：{@code transformSkull(data, null, null)} 在读入后直接原样返回
     * 入参、<b>不经过写出预算</b>，因此这里的异常只可能来自读入侧——独立审查的变异实测：把读入判据的阈值
     * 放宽成 {@code Integer.MAX_VALUE}（文案不动），走 {@code (0,1)} 的断言仍会被<b>写出侧深度</b>接住而
     * 全绿；换成提前返回支后该变异才被杀。<b>准确边界</b>：同一份载荷、同样的报错文本，
     * <b>静态变换入口内</b>只有这条路径能把读入层与写出层分开（{@code validate} / {@code i} /
     * {@code uu(c)} 同样只走读入侧，但它们是别的入口——独立审查实测放宽读入深度阈值的全局变异被这四条
     * 一起杀掉，所以别把本条读成"全仓唯一的分层手段"）。</p>
     */
    @Test
    public void oo2StaticTransformReadPathDepthNamesTheRuntimeKey() throws IOException {
        int depthLimit = ServerPlacementConfig.getMaxNbtDepth();
        NBTTagCompound deepInput = plainSkull();
        appendLevels(deepInput, depthLimit + 6);
        // 前置只声明"字节很小"：提前返回支根本不查写出预算，这条路径上兜字节的是解码上限，
        // 而本用例要钉的是深度层。原先这里还有一条与主断言逐字相同的 assertThrows——独立审查实测它
        // 不提供任何鉴别力（删掉后，放宽读入深度阈值的变异仍被主断言杀掉），故删。
        assertTrue("前置：入参字节很小（异常只可能来自读入深度判据，与写出预算无关）",
            payload(deepInput).length < 128 * 1024);

        MalformedBlueprintException failure = assertThrows("静态路径读入侧深度超限必须被拒",
            MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.transformSkull(
                new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deepInput)), null, null));
        assertTrue("读入侧深度必须点名运行态键、且以判据段结尾：" + failure.getMessage(),
            failure.getMessage().trim().endsWith(
                "exceeds the depth limit of " + depthLimit + " (bound by maxNbtDepth (" + depthLimit + "))"
                    + "; lower that limit to tighten it or shrink the blueprint"));
    }

    /**
     * 变换产出同样过<b>写出预算</b>：否则插件能借变换路径造出本端读不回的 payload。
     *
     * <p><b>关键是"被拒发生在哪一层"</b>：解码上限判的是<b>入参 payload</b>（本例只有几十字节），
     * 插件产出 8 MiB 之后才轮到写出预算那一行；因此把 {@code transformSkull} 里那一行删掉，本用例必失败
     * （独立审查把它作为变异 M-C 复现过）。删掉后就没有任何判据拦得住 8 MiB 产出——既超出本端 wire 1 MiB，
     * 也超出解码上限 4 MiB，落盘就是一份读不回的档案。</p>
     */
    @Test
    public void pTransformRejectsPayloadsPushedOverTheBudgetByPlugins() throws IOException {
        assertTrue("前提：本例载荷要落在「解码放行、写出预算拒收」之间，运行态 wire 上限需小于 8 MiB，实际 "
            + ServerPlacementConfig.getMaxTileEntityPayloadBytes(),
            ServerPlacementConfig.getMaxTileEntityPayloadBytes() < 8 * 1024 * 1024);
        MalformedBlueprintException failure = assertThrows("变换产出的 payload 必须过写出预算判据",
            MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.transformSkull(
                new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(overWireSkull())), 0, 1));
        assertTrue("报错要指向写出预算（而不是解码上限）：" + failure.getMessage(),
            failure.getMessage().contains("payload byte limit of"));
    }

    /**
     * 对照组：<b>输入本身</b>就超解码上限时，拒收必须发生在<b>读入</b>那一层，且消息只点名解码上限。
     *
     * <p>与 {@code p} 配对，两条一起把"读入 = 解码上限 / 写出 = 两键较小者"这个口径差钉住：
     * 只留 {@code p} 的话，把两条判据合并成一条（或让读入也按 min 判）也能全绿。</p>
     *
     * <p><b>输入必须自带超限字节</b>：靠插件在 {@code onApply} 里吹大是在<b>变换产出</b>那一步发生的，
     * 读入时输入还很小（实测：触发字段本身只有 52 字节，一整套"读入期拒收"的断言会落到写出分支上）。
     * 因此这里用一份自带大填充的输入（填充量 = 运行态解码上限 + 4096），不靠插件造字节。</p>
     *
     * <p><b>本条钉"层"与<b>消息原文</b></b>：断言要求消息<b>以</b>完整判据段结尾——
     * {@code exceeds the decode limit of <上限> (bound by maxDecompressedTileEntityPayloadBytes (<上限>));
     * raise the limit or shrink the blueprint}。只查"含某个子串"太松（审查实测：段后追加
     * {@code ; this is the smaller of the two payload keys} 这类假话，含子串的写法<b>全量存活</b>）。
     * 把读入<b>阈值</b>改成两键较小者而消息不动，本条仍不会失败——那条口径差由 {@code ss} 的正向断言负责。</p>
     */
    @Test
    public void ppTransformRejectsPayloadsBeyondTheDecodeLimitAtReadTime() throws IOException {
        int decodeLimit = ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes();
        // 造一份自带超限字节的输入：填充量按解码上限给足（不要"精确到字节"——NBT 字节数组的长度前缀
        // 宽度会随填充量跨过 65535/16777215 这两档而变化，按目标长度倒推填充量是不稳的）
        NBTTagCompound oversized = plainSkull();
        oversized.setByteArray("Pad", new byte[decodeLimit + 4096]);
        assertTrue("前置：输入必须真的超限",
            payload(oversized).length > decodeLimit);

        MalformedBlueprintException failure = assertThrows("解码上限之外的输入必须在读入期就被拒",
            MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(oversized)), 0, 1));
        // 判据段必须是消息的**结尾**：只查子串时，在其后追加"两键取较小者"这类假话仍会通过
        //（独立审查实测 M-READ-MSG-TRAILING-MIN 全量存活）。要求 endsWith 把"段后追加说法"一并封住。
        String expectedTail = "exceeds the decode limit of " + decodeLimit
            + " (bound by maxDecompressedTileEntityPayloadBytes (" + decodeLimit + "))"
            + "; raise the limit or shrink the blueprint";
        assertTrue("读入侧消息必须以判据段结尾（不得在段后追加任何说法）：" + failure.getMessage(),
            failure.getMessage().trim().endsWith(expectedTail));
        assertFalse("读入侧不得把 wire 键说成绑定项：" + failure.getMessage(),
            failure.getMessage().contains("maxTileEntityPayloadBytes"));
    }

    /**
     * 写出侧字节预算是「运行态 wire / 存储上限」与「解码上限」的<b>较小者</b>。
     *
     * <p>只按解码上限判，会让 (wire, decode] 区间「采得下、读不回」——独立审查用探针实测过
     * 1,052,710 字节：采集与 {@code validate} 都放行，落盘后读回被 QZBP 的 wire 上限拒绝。</p>
     *
     * <p><b>前提（如实登记）</b>：本条要求运行态 wire 上限大于 4096，否则「4096 以内必被拒」这一半会退化
     * （两个键谁更小取决于运行态）。出厂默认是 1 MiB，比 4096 大三个数量级；{@code ee} 用探针把「读的是
     * 运行态键」这件事本身也钉住了。</p>
     */
    @Test
    public void qStorageBudgetIsTheSmallerOfWireAndDecodeLimits() throws IOException {
        int wireLimit = ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        assertTrue("前提：运行态 wire 上限应远大于本例用的 4096（出厂默认 1 MiB），实际 " + wireLimit,
            wireLimit > 4096);
        // 解码上限放到 8 MiB：这样"被拒"只可能来自运行态 wire / 存储上限
        MinecraftTileEntityDataAdapter generousDecode = new MinecraftTileEntityDataAdapter(16, 8 * 1024 * 1024);

        NBTTagCompound overWire = sample("test:te_over_wire");
        overWire.setByteArray("Pad", new byte[wireLimit + 4096]);
        MalformedBlueprintException overWireFailure = assertThrows(
            "超过 wire / 存储上限的载荷必须被拒（否则采得下、读不回）",
            MalformedBlueprintException.class, () -> generousDecode.encodeForStorage(overWire));
        assertTrue("写出侧报出的预算是两键里的较小者（此处即运行态 wire 上限），且必须以判据段结尾："
                + overWireFailure.getMessage(),
            overWireFailure.getMessage().trim().endsWith(
                "payload byte limit of " + wireLimit + " (bound by maxTileEntityPayloadBytes (" + wireLimit + "))"
                    + "; raise the limit or shrink the blueprint"));

        // 解码上限压到 4096 以下时，较小者换成解码上限这一侧：同一个实例的预算必须跟着变，
        // 否则「取较小者」退化成了「只取一个键」
        MinecraftTileEntityDataAdapter tightDecode = new MinecraftTileEntityDataAdapter(16, 2048);
        NBTTagCompound mid = sample("test:te_mid");
        mid.setByteArray("Pad", new byte[4096]);
        MalformedBlueprintException tightFailure = assertThrows(
            "解码上限更小时必须按解码上限判",
            MalformedBlueprintException.class, () -> tightDecode.encodeForStorage(mid));
        assertTrue("此时较小者是实例的解码上限 2048：写出侧固定的三条来源分支里，这一支也必须有结尾契约："
                + tightFailure.getMessage(),
            tightFailure.getMessage().trim().endsWith(
                "payload byte limit of 2048 (bound by the adapter's fixed decode limit"
                    + " (2048 bytes per instance)); raise the limit or shrink the blueprint"));

        NBTTagCompound withinWire = sample("test:te_within_wire");
        withinWire.setByteArray("Pad", new byte[Math.max(1, wireLimit / 2)]);
        ComponentData accepted = generousDecode.encodeForStorage(withinWire);
        assertTrue("放行结果必须同时落在写出预算与读回侧的 wire 上限内（两侧口径钉在一起）",
            accepted.getPayload().length <= ServerPlacementConfig.getMaxTileEntityPayloadBytes()
                && accepted.getPayload().length
                    <= ServerPlacementConfig.decodePolicy().getMaxTileEntityPayloadBytes());
    }

    /**
     * <b>读入的阈值只按解码上限，不按两键较小者</b>——这条口径差的<b>正向</b>防线。
     *
     * <p>为什么需要它：{@code p}/{@code pp} 只钉住了"被拒时在哪一层、消息怎么写"，把读入阈值改成
     * {@code min(wire, decode)}（消息不动）时它们<b>全绿</b>——独立审查的变异实测（全量 296 用例存活）。
     * 那条改动的真实后果是：本端能写出、也能被 wire 键接受、只是在解码上限内的 payload，读回端会
     * 拒收（wire 键只管存储，不该管解码）。唯一能把它抓住的断言是<b>放行</b>一个落在 (wire, decode]
     * 区间里的合法 payload。</p>
     *
     * <p><b>本条只压读入侧</b>：写出侧预算取两键较小者由 {@code q} / {@code ee} / {@code k} 负责
     * （此处若顺手断言"写不出去"，拒收其实来自本用例用的固定实例自己的 4096 上限，与运行态 wire 键无关——
     * 独立审查指出过这半条是冗余断言，已删）。</p>
     *
     * <p><b>放行断言必须配反向对照</b>：单靠"大载荷 validate 通过"，在 {@code validate} 被改成空实现时
     * 也是绿的（审查实测 M-VALIDATE-NOOP 单类 21/21 全绿）。因此同一份载荷再补一条<b>带尾随字节</b>的
     * 负例，并断言报的就是<b>尾随字节</b>——不是"随便抛个 IOException 就算数"：<b>反向对照的载荷必须留
     * 足余量</b>，否则 +1 字节会先被解码上限拦下、尾随判定根本没执行（审查实测：载荷恰好顶到解码上限时，
     * 报的是 "exceeds the decode limit"，尾随判据不承重）。这里用固定的 1 MiB 填充并显式断言余量。</p>
     */
    @Test
    public void ssReadPathAdmitsPayloadsBetweenTheWireAndDecodeLimits() throws IOException {
        int wireLimit = ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        int decodeLimit = ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes();
        assertTrue("前提：两个键必须不同（wire " + wireLimit + " / decode " + decodeLimit + "），否则本条无意义",
            wireLimit < decodeLimit);

        int target = (int) ((wireLimit + (long) decodeLimit) / 2);
        byte[] between = payload(paddedSkull(target));
        assertTrue("前置：载荷要落在 (wire, decode] 之间，实际 " + between.length,
            between.length > wireLimit && between.length <= decodeLimit);

        ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, between));

        // 反向对照：填充固定 1 MiB 且必须离解码上限足够远（本例默认 4 MiB），这样 +1 字节只会撞上尾随判定
        byte[] control = payload(paddedSkull(1024 * 1024));
        assertTrue("前置：对照载荷必须离解码上限留有余量，实际 " + control.length + " / 上限 " + decodeLimit,
            control.length + 2 < decodeLimit);
        byte[] withTrailing = new byte[control.length + 1];
        System.arraycopy(control, 0, withTrailing, 0, control.length);
        IOException failure = assertThrows("反向对照：加一个尾随字节必须被拒——否则上面的放行断言可能是空跑",
            IOException.class, () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, withTrailing)));
        assertTrue("而且必须报的是尾随字节（不是被解码上限拦下）：" + failure.getMessage(),
            failure.getMessage().contains("trailing bytes"));
    }

    /** 在 NBT 里追加 N 层嵌套 compound（每层只多几字节，用来单独压深度判据）。 */
    private static void appendLevels(NBTTagCompound root, int levels) {
        NBTTagCompound current = root;
        for (int i = 0; i < levels; i++) {
            NBTTagCompound nested = new NBTTagCompound();
            current.setTag("Deep", nested);
            current = nested;
        }
    }

    /** 头颅 NBT + 大填充（不带任何触发字段，插件不会动它）。 */
    private static NBTTagCompound paddedSkull(int padBytes) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Skull");
        nbt.setByte("SkullType", (byte) 1);
        nbt.setByte("Rot", (byte) 0);
        nbt.setByteArray("Pad", new byte[padBytes]);
        return nbt;
    }

    /**
     * <b>无参实例（=生产路径）在运行态解码键更小时，报错必须点名该配置键，不得说成"本实例的固定上限"</b>。
     *
     * <p>为什么需要它：报错来源曾用 {@code limits[0] > 0} 反推"是不是固定实例"，而运行态路径下深度恒为正
     * （默认 16），于是无参实例也被误判成固定实例 ⇒ 消息指向一个<b>运维调不动的旋钮</b>（独立审查实测：
     * 运行态 wire=8 MiB / decode=1 MiB 时，无参实例报 "the adapter's fixed decode limit"）。静态
     * {@code transformSkull} 同样经过这条路径。本条把运行态 wire 抬到高于 decode，再断言消息点名的是
     * <b>运行态解码键</b>，且不得出现 "fixed"。</p>
     */
    @Test
    public void rrRuntimeDecodeKeyIsNamedWhenItBindsTheWriteBudget() throws Exception {
        long originalWire = runtimeWireLimit();
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        try {
            setRuntimeWireLimit(4L * 1024 * 1024);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 256L * 1024);

            NBTTagCompound payload = sample("test:te_runtime_decode_binds");
            payload.setByteArray("Pad", new byte[512 * 1024]);
            MalformedBlueprintException failure = assertThrows(
                "运行态解码键更小时必须按它判",
                MalformedBlueprintException.class, () -> ADAPTER.encodeForStorage(payload));
            // 这一支（非固定实例 + 运行态解码键绑住）此前只有 contains，段后追加假话能存活
            assertTrue("运行态解码键支同样要有结尾契约：" + failure.getMessage(),
                failure.getMessage().trim().endsWith(
                    "payload byte limit of 262144 (bound by maxDecompressedTileEntityPayloadBytes (262144))"
                        + "; raise the limit or shrink the blueprint"));
        } finally {
            setRuntimeWireLimit(originalWire);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            // 还原本身也要承重：审查的变异实测——把 finally 整段删掉，全量用例仍然全绿（污染只在本类内可见，
            // 最终由 @AfterClass 兜回），也就是说"还原"当时没有任何防线
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
            assertEquals("本用例改过运行态 decode，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
        }
    }

    /**
     * <b>字节与深度的报错都必须点名真正的来源</b>（读入侧与写出侧都在内）：固定实例给的值与调用方传参
     * 都不是配置键。
     *
     * <p>为什么需要它：写出侧三源如实区分修好后，读入侧仍把键名硬编码进消息——固定 {@code (16,4096)} 且
     * 运行态解码键为 4 MiB 时，消息称"解码上限 4096 是 maxDecompressedTileEntityPayloadBytes"（该键当时
     * 是 4194304，且对这个实例无效）；显式重载 {@code validate(data, 16, 1234)} 同理。独立审查实测这两条
     * 文案<b>两个方向都没有防线</b>（连"改成正确写法"的变异都全量存活）。</p>
     */
    @Test
    public void uuPayloadLimitErrorsNameTheirRealSource() throws IOException {
        // (a) 固定实例：字节上限来自构造器
        MinecraftTileEntityDataAdapter small = new MinecraftTileEntityDataAdapter(16, 4096);
        MalformedBlueprintException fixedByte = assertThrows("固定实例的字节上限必须被拒",
            MalformedBlueprintException.class,
            () -> small.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(paddedSkull(8192)))));
        assertTrue("字节上限必须点名构造器：" + fixedByte.getMessage(),
            fixedByte.getMessage().contains("bound by the adapter's fixed decode limit (4096 bytes per instance)"));
        assertFalse("不得把这个值说成配置键：" + fixedByte.getMessage(),
            fixedByte.getMessage().contains("maxDecompressedTileEntityPayloadBytes"));

        // (b) 固定实例：深度上限来自构造器
        MinecraftTileEntityDataAdapter shallow = new MinecraftTileEntityDataAdapter(8, 1024 * 1024);
        MalformedBlueprintException fixedDepth = assertThrows("固定实例的深度上限必须被拒",
            MalformedBlueprintException.class,
            () -> shallow.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deep("test:te_fixed_depth", 12)))));
        assertTrue("深度上限必须点名构造器：" + fixedDepth.getMessage(),
            fixedDepth.getMessage().contains("bound by the adapter's fixed depth limit (8 levels per instance)"));
        assertFalse("不得把这个值说成 server limit / maxNbtDepth：" + fixedDepth.getMessage(),
            fixedDepth.getMessage().contains("server limit")
                || fixedDepth.getMessage().contains("maxNbtDepth"));

        // (c) 显式重载：两个上限都来自调用方传参
        int payloadBytes = 4096;
        NBTTagCompound big = paddedSkull(payloadBytes);
        MalformedBlueprintException callerByte = assertThrows("调用方给的字节上限必须生效",
            MalformedBlueprintException.class,
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(big)), 16, 1234));
        assertTrue("字节上限必须点名调用方传参：" + callerByte.getMessage(),
            callerByte.getMessage().contains("bound by the per-call decode limit (1234 bytes, passed by the caller)"));

        MalformedBlueprintException callerDepth = assertThrows("调用方给的深度上限必须生效",
            MalformedBlueprintException.class,
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deep("test:te_caller_depth", 6))), 4, 1024 * 1024));
        assertTrue("深度上限必须点名调用方传参：" + callerDepth.getMessage(),
            callerDepth.getMessage().contains("bound by the per-call depth limit (4 levels, passed by the caller)"));

        // (d) 写出侧深度：同一条判据也必须按来源报。审查实测过这里漏传来源的后果——固定 (8, …) 的写出
        //     报 "bound by maxNbtDepth (8)"，而运行态该键是 16（运维照它调不会改变实例行为）。
        //     断言用 endsWith：段后追加任何说法都算失败（深度消息此前没有等价防线）。
        MalformedBlueprintException writeDepth = assertThrows("写出侧深度上限必须生效",
            MalformedBlueprintException.class,
            () -> shallow.encodeForStorage(deep("test:te_write_depth", 12)));
        assertTrue("写出侧深度报错必须以判据段结尾，且点名构造器：" + writeDepth.getMessage(),
            writeDepth.getMessage().trim().endsWith(
                "exceeds the depth limit of 8 (bound by the adapter's fixed depth limit (8 levels per instance))"
                    + "; lower that limit to tighten it or shrink the blueprint"));
        assertFalse("写出侧深度报错不得把构造器值说成 maxNbtDepth：" + writeDepth.getMessage(),
            writeDepth.getMessage().contains("maxNbtDepth"));
    }

    /**
     * <b>无参实例（=仓内三条生产构造点用的形态）路径的来源与深度判据</b>。
     *
     * <p>为什么需要它：本类此前的来源断言只盖住固定实例、显式重载与两条静态路径，<b>无参实例路径是空的</b>
     * ——独立审查实测：把 `decode()` / `encodeForStorage()` 的运行态来源改掉、或把无参实例的写出侧深度判据
     * 放宽，全类 27 用例<b>全绿</b>（M10/M11/M12/M17）。这里用无参实例各压一侧：读入侧用 `validate`、
     * 写出侧用 `capture`（`encodeForStorage` 是包内可见，从公开入口走更贴近生产）。</p>
     */
    @Test
    public void xxNoArgInstancePathsNameTheRuntimeKeysAndEnforceDepth() throws IOException {
        int depthLimit = ServerPlacementConfig.getMaxNbtDepth();

        // 读入侧：来源 + 深度判据
        NBTTagCompound deepInput = plainSkull();
        appendLevels(deepInput, depthLimit + 6);
        MalformedBlueprintException readFailure = assertThrows("无参实例的读入侧深度超限必须被拒",
            MalformedBlueprintException.class,
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deepInput))));
        assertTrue("无参实例读入侧必须点名运行态深度键且以判据段结尾：" + readFailure.getMessage(),
            readFailure.getMessage().trim().endsWith(
                "exceeds the depth limit of " + depthLimit + " (bound by maxNbtDepth (" + depthLimit + "))"
                    + "; lower that limit to tighten it or shrink the blueprint"));

        // 写出侧：深度判据 + 来源（探针实体把给定 NBT 原样 writeToNBT 出来）
        NBTTagCompound deepEntityNbt = plainSkull();
        appendLevels(deepEntityNbt, depthLimit + 6);
        MalformedBlueprintException writeFailure = assertThrows("无参实例采集时的深度上限必须生效",
            MalformedBlueprintException.class,
            () -> ADAPTER.capture(new StubWorld(new NbtBackedTileEntity(deepEntityNbt)), 0, 0, 0));
        assertTrue("无参实例写出侧必须点名运行态深度键且以判据段结尾：" + writeFailure.getMessage(),
            writeFailure.getMessage().trim().endsWith(
                "exceeds the depth limit of " + depthLimit + " (bound by maxNbtDepth (" + depthLimit + "))"
                    + "; lower that limit to tighten it or shrink the blueprint"));
    }

    /**
     * <b>写出预算与绑定项必须来自"读一次传进来"的那一个值</b>——不允许内部重读运行态。
     *
     * <p>为什么需要它：这条不变量是上一批为消除竞态（预算读一次、绑定项再读一次⇒文案自相矛盾）而立的，
     * 但它只是<b>结构约定</b>——把 {@code storageByteBudget} 或 {@code bindingLimit} 内部改回自己读运行态，
     * 全量用例<b>无一响应</b>（独立审查实测两个变异都存活，同时竞态复现率 4.05%）。这里直接传一个与运行态
     * <b>明显不同</b>的 wire 值，断言预算与文案都跟着参数走：内部一旦重读，两个断言立刻失败。</p>
     *
     * <p><b>这条防线的边界（如实登记，勿高估）</b>：它只覆盖 {@code storageByteBudget} /
     * {@code bindingLimit} 两个<b>方法体内部</b>的重读。<b>生产调用点</b>（{@code encodeForStorage} /
     * {@code transformSkull}）若被改回在调用处再读一次运行态，本用例<b>无法察觉</b>——单线程下重读取到
     * 同一个值、文案依旧自洽，只有并发窗口才重现矛盾文案（独立审查的对照：调用点重读的变异下 40 万次
     * 尝试出现 58 条自相矛盾文案，基线 0 条）。调用点的"读一次向下传"由结构事实（读取点唯一）与代码审查
     * 保证，不用"接缝被压住"冒充"调用点被压住"。</p>
     *
     * <p><b>已知的不可分辨项（免下轮重复排查）</b>：静态变换路径与无参实例的深度来源文案<b>逐字相同</b>
     * （两侧都是 {@code maxNbtDepth (N)}），因此把这两处来源"互换"在结构上无法用文案区分；能分辨的是任一侧
     * 被换成"固定实例 / server limit"口径（独立审查实测这两种变异都被杀）。</p>
     */
    @Test
    public void vvStorageBudgetAndBindingComeFromThePassedWireLimitNotAReread() throws Exception {
        int runtimeWire = ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        int decodeLimit = ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes();
        assertTrue("前提：本条只在运行态 wire 小于解码上限时有分辨力（wire " + runtimeWire
                + " / decode " + decodeLimit + "），否则两条断言都会退化",
            runtimeWire < decodeLimit);
        int passedWire = runtimeWire + 12345;
        Object limits = ADAPTER.effectiveLimitsForTest();

        assertEquals("预算必须按传入的 wire 值算，不得内部重读运行态",
            Math.min(passedWire, decodeLimit),
            AdapterSeamTestBridge.storageByteBudget(passedWire, limits));
        assertTrue("绑定项必须点名传入的那个值：" + AdapterSeamTestBridge.bindingLimit(passedWire, limits),
            AdapterSeamTestBridge.bindingLimit(passedWire, limits)
                .contains("maxTileEntityPayloadBytes (" + passedWire + ")"));

        // 接缝必须与生产口径一致：固定实例的接缝要返回它自己的两个上限与"固定实例"来源
        MinecraftTileEntityDataAdapter fixed = new MinecraftTileEntityDataAdapter(7, 1024);
        Object fixedLimits = fixed.effectiveLimitsForTest();
        assertEquals("接缝必须返回该实例自己的字节上限（不得写死运行态值）",
            1024, AdapterSeamTestBridge.storageByteBudget(999999, fixedLimits));
        assertTrue("接缝也必须带上固定实例的来源：" + AdapterSeamTestBridge.bindingLimit(999999, fixedLimits),
            AdapterSeamTestBridge.bindingLimit(999999, fixedLimits)
                .contains("the adapter's fixed decode limit (1024 bytes per instance)"));

        // 来源标志本身也要可分辨：无参实例的接缝必须报"运行态"，固定实例的接缝必须报"固定实例"。
        // （此前这段只断言了公开 validate() 的**文案**，接缝的返回值没人看——把接缝改成"值不变、只把来源
        // 标志写死成固定实例"，用例照样全绿。公开路径正确不等于接缝正确，这条补的就是那个空洞。）
        Number originalDepth = runtimeNumberField("maxNbtDepth");
        try {
            setRuntimeNumberField("maxNbtDepth", 7L);
            Object noArgLimits = new MinecraftTileEntityDataAdapter().effectiveLimitsForTest();
            Object fixedLimitsForDepth = new MinecraftTileEntityDataAdapter(7, 8 * 1024 * 1024)
                .effectiveLimitsForTest();
            assertEquals("无参实例的接缝必须按运行态值报深度来源（运行态深度此刻是 7）",
                "maxNbtDepth (7)", AdapterSeamTestBridge.depthBinding(noArgLimits));
            assertEquals("固定实例的接缝必须按构造器报深度来源",
                "the adapter's fixed depth limit (7 levels per instance)",
                AdapterSeamTestBridge.depthBinding(fixedLimitsForDepth));
        } finally {
            setRuntimeNumberField("maxNbtDepth", originalDepth.longValue());
        }
    }

    /**
     * 「写出预算读的是<b>运行态</b> wire 键」——离了这条，把预算换成常量 1 MiB（恰好等于出厂默认）全量用例
     * 无人能挡（独立审查的变异实测：M10 存活）。
     *
     * <p>做法是把运行态静态字段临时改小：{@code ServerPlacementConfig} 的键没有 setter，运行态的正常写路径
     * 是 {@code ServerConfigMutationService} 的 draft/save（那条路径需要已 bootstrap 的 {@code ConfigManager}，
     * 在纯 JVM 里取决于测试执行顺序，不可依赖）。这里只为一个用例短时改值，finally 还原——与
     * {@code ServerPlacementConfigTest} 用写路径改值是同一目的、更低的前提要求。</p>
     */
    @Test
    public void eeWriteBudgetReadsTheRuntimeWireKeyInsteadOfAConstant() throws Exception {
        long original = runtimeWireLimit();
        try {
            // 固定实例的解码上限给 8 MiB：预算若只由实例决定，2048 字节必然放行
            MinecraftTileEntityDataAdapter generousDecode = new MinecraftTileEntityDataAdapter(16, 8 * 1024 * 1024);
            NBTTagCompound payload = sample("test:te_runtime_wire");
            payload.setByteArray("Pad", new byte[2048]);

            setRuntimeWireLimit(1024L);
            MalformedBlueprintException failure = assertThrows(
                "运行态 wire 上限调小后，写出预算必须立刻跟着收紧（否则运维改了键却不见效）",
                MalformedBlueprintException.class, () -> generousDecode.encodeForStorage(payload));
            assertTrue("运行态 wire 键绑住预算时同样要有结尾契约：" + failure.getMessage(),
                failure.getMessage().trim().endsWith(
                    "payload byte limit of 1024 (bound by maxTileEntityPayloadBytes (1024))"
                        + "; raise the limit or shrink the blueprint"));

            setRuntimeWireLimit(4096L);
            assertTrue("运行态放宽后同一实例必须立刻放行",
                generousDecode.encodeForStorage(payload).getPayload().length > 0);
        } finally {
            setRuntimeWireLimit(original);
        }
        assertEquals("用例结束后运行态必须还原", original, runtimeWireLimit());
    }

    private static long runtimeWireLimit() throws Exception {
        return runtimeLongField("maxTileEntityPayloadBytes");
    }

    private static void setRuntimeWireLimit(long value) throws Exception {
        setRuntimeLongField("maxTileEntityPayloadBytes", value);
    }

    /**
     * 直接改运行态的限额字段。
     *
     * <p>运行态的正常写路径是 {@code ServerConfigMutationService} 的 draft/save（要已 bootstrap 的
     * {@code ConfigManager}，纯 JVM 里取决于执行顺序，不可依赖）；本类只需要"某个键此刻是多少"可被钉住，
     * 因此直接改静态字段，由 {@code @BeforeClass} / {@code @AfterClass} 与各用例的 finally 负责还原。</p>
     */
    private static long runtimeLongField(String name) throws Exception {
        return runtimeNumberField(name).longValue();
    }

    /**
     * 读写运行态字段（按字段<b>实际类型</b>分派）。
     *
     * <p>注意两个 payload 限额键是 {@code long}、{@code maxNbtDepth} 是 {@code int}：对 int 字段调
     * {@code Field.setLong} 会抛 {@code IllegalArgumentException}（实测踩过），因此这里按类型分派。</p>
     */
    private static Number runtimeNumberField(String name) throws Exception {
        Field field = ServerPlacementConfig.class.getDeclaredField(name);
        field.setAccessible(true);
        Object value = field.get(null);
        return (Number) value;
    }

    private static void setRuntimeLongField(String name, long value) throws Exception {
        setRuntimeNumberField(name, value);
    }

    private static void setRuntimeNumberField(String name, long value) throws Exception {
        Field field = ServerPlacementConfig.class.getDeclaredField(name);
        field.setAccessible(true);
        Class<?> type = field.getType();
        if (type == int.class) {
            // 显式范围校验：直接 (int) 转换会静默截断（实测 2^32+5 → 5），把"写错值"伪装成"写成功"
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(name + " value out of int range: " + value);
            }
            field.setInt(null, (int) value);
        } else if (type == long.class) {
            field.setLong(null, value);
        } else {
            throw new IllegalArgumentException("unsupported runtime field type: " + type);
        }
    }

    /**
     * 「坐标由核心在解析之后写入」——插件改写不了目标格。
     *
     * <p>这条不变量此前登记为「纯 JVM 无证据」；可写的 {@code World} 桩（覆盖
     * {@code setTileEntity} / {@code removeTileEntity}）加上自洽读写的探针实体后，它可以在纯 JVM 下
     * 被钉住。插件在 {@code onApply} 里把坐标写成 999，核心仍在解析之后按目标格写入。</p>
     *
     * <p>apply 成功不附带 matches 校验；此处断言核心写下的坐标不被插件左右，
     * 独立调用 matches 仍可检测与规范 payload 的差异。</p>
     */
    @Test
    public void rCoreWritesTargetCoordinatesAfterPluginProcessing() throws IOException {
        TileEntityCodecs.register(Collections.singletonList(PROBE_ENTITY_ID), new HijackingCodec("test:probe-hijack"));

        StubWorld world = new StubWorld(null);
        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(probeNbt(8)));

        assertTrue("写调用完成即成功，不再附带规范payload比较", FIXED.apply(world, 7, 8, 9, data));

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

    /** 「原样吐出给定 NBT」的探针实体 id（供无参实例的写出侧用例）。 */
    private static final String NBT_BACKED_ENTITY_ID = "qz_architect:test_nbt_backed_te";

    /** 采集期插件接线用例专用的实体 id（{@code TileEntityCodecs} 按 id fail-fast，故必须独立）。 */
    private static final String CAPTURE_WIRING_ENTITY_ID = "qz_architect:test_capture_wiring_te";

    static {
        // 注意：下面两个注册是**整个测试 JVM** 的（进程级单例）——探针实体映射与头颅插件都常驻。
        // 插件只在载荷带 QzMigrate / QzInflateOverWire / QzDeepen / QzDeepenTo 触发字段时动手，
        // 故不会影响其它测试类；将来若有用例真的用这些触发字段，需要先在这里协调。
        //
        // 进程级副作用清单（独立审查实测；注册表没有 unregister 通道，跑完不还原）：
        //   · 实体映射：nameToClassMap 20 → 22（本类两个探针实体 id）；
        //   · TileEntityCodecs：入口 0 项 → 出口 12 项（本静态块注册的 SkullTestCodec ＋ 各用例注册的
        //     11 个测试 id）——注意 src/main 在该扩展点上<b>没有任何内置贡献者</b>（只有 freeze），
        //     这 12 项全部来自测试源；别把它读成"仓内已有的内置插件"。
        //   实测多种执行顺序（含本类最前 / 最后）下全量测试 0 失败，当前不构成冲突
        //   （别写死用例条数：它随用例增加而过期，独立审查已抓到一次 310 vs 313 的陈旧数字）。
        // writeToNBT 要求实体类已映射（未映射时原版直接抛 RuntimeException）
        TileEntity.addMapping(ProbeTileEntity.class, PROBE_ENTITY_ID);
        TileEntity.addMapping(NbtBackedTileEntity.class, NBT_BACKED_ENTITY_ID);
        // 同一实体 id 上同优先级只允许一个贡献者（注册表 fail-fast），因此两个变换用例共用一个插件，
        // 按载荷里的触发字段区分行为
        TileEntityCodecs.register(Collections.singletonList("Skull"), new SkullTestCodec());
    }

    private static NBTTagCompound markedSkull() {
        return skullNbt(true, false);
    }

    /** 无触发字段的头颅载荷（插件不动它）。 */
    private static NBTTagCompound plainSkull() {
        return skullNbt(false, false);
    }

    /**
     * <b>两键相等</b>时文案必须同时点名两侧，且"固定实例"这一侧不能被写成运行态解码键。
     *
     * <p>为什么需要它：相等分支曾只报运行态两键（把<b>构造器</b>给的 1048576 说成运行态解码键，而该键实际是
     * 4 MiB、对本实例无效）。独立审查的变异实测：把相等分支改成只报 wire 键，全量 298 用例<b>存活</b>。
     * 本用例把运行态 wire 临时压到与固定实例解码上限相等（4096），从而把那条分支钉住。</p>
     */
    @Test
    public void ttEqualLimitsNameBothSidesIncludingTheFixedInstanceSource() throws Exception {
        long originalWire = runtimeWireLimit();
        try {
            setRuntimeWireLimit(4096L);
            NBTTagCompound payload = sample("test:te_equal_limits");
            payload.setByteArray("Pad", new byte[8192]);
            MalformedBlueprintException failure = assertThrows(
                "两键相等时同样要拒收",
                MalformedBlueprintException.class, () -> FIXED.encodeForStorage(payload));
            assertTrue("相等分支同样要有结尾契约（此前只有 contains，段后追加假话能存活）："
                    + failure.getMessage(),
                failure.getMessage().trim().endsWith(
                    "payload byte limit of 4096 (bound by maxTileEntityPayloadBytes (4096) and"
                        + " the adapter's fixed decode limit (4096 bytes per instance) — both are 4096;"
                        + " raising either one alone does not raise the budget)"
                        + "; raise the limit or shrink the blueprint"));
            assertTrue("固定实例那一侧必须点名构造器，不得写成运行态解码键：" + failure.getMessage(),
                failure.getMessage().contains("the adapter's fixed decode limit (4096 bytes per instance)")
                    && !failure.getMessage().contains(
                        "maxDecompressedTileEntityPayloadBytes (4096)"));
        } finally {
            setRuntimeWireLimit(originalWire);
            assertEquals("本用例改过运行态，finally 必须还原", originalWire, runtimeWireLimit());
        }
    }

    /**
     * <b>无参实例（=仓内三条生产构造点用的形态）的读入字节判据既按运行态解码键、也按它的当前值</b>。
     *
     * <p>为什么需要它：本类此前的读入字节断言只盖住固定实例（{@code uu(a)}）、显式重载（{@code uu(c)}）、
     * 静态变换（{@code pp}）与"(wire, decode] 区间必须放行"（{@code ss}），<b>无参实例这一格是空的</b>——
     * 独立审查实测：把 {@code decode()} 里<b>仅无参分支</b>的字节上限改成"直接不判"
     * （{@code limits.fixedInstance ? limits.bytes : Integer.MAX_VALUE}）或改成 {@code limits.bytes - 1}
     * （消息数字不动），<b>引入本条之前的提交（{@code 868d9e7}，28 用例）全绿</b>；
     * HEAD 下这两个变异由本条与 {@code ccc} 一起杀掉（两者都含读入字节边界断言，属重叠覆盖，不是各杀一个）。
     * <b>提交号别写错</b>：{@code 49d1298} 是本条引入前的<b>再前一个</b>提交（27 用例），把它当对照会得出
     * 不同的用例数——独立审查逐版本实跑过这三个数（27 / 28 / 32），别凭印象填。
     * <b>作用域必须写清</b>：把 {@code decode()} 的字节上限整体换成常量（例如 4 MiB）属<b>宽变异</b>，
     * 它会同时打中固定实例支——同一基点（49d1298）下由 {@code uu(a)} 杀掉；那种写法不能用来证明
     * "这一格曾是空的"。<b>措辞坑</b>：本类里的"父提交"要写成"引入本条之前的提交"——{@code yy} 由
     * {@code b88ec4c} 引入，拿 {@code b88ec4c} 当对照时它自己就会杀掉那些变异，结论正好反过来。</p>
     *
     * <p>同时压住<b>相等边界</b>：{@code payload.length == 上限} 必须放行。做法是先把载荷长度测出来，
     * 再把运行态解码键设成它本身——把 {@code >} 改成 {@code >=} 时这条放行断言失败。</p>
     */
    @Test
    public void yyNoArgReadByteLimitFollowsTheRuntimeDecodeKeyAtItsBoundary() throws Exception {
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        try {
            byte[] overLimit = payload(paddedSkull(64 * 1024));
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 8192L);
            MalformedBlueprintException failure = assertThrows(
                "无参实例的读入字节上限必须按运行态解码键判",
                MalformedBlueprintException.class, () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, overLimit)));
            assertTrue("无参实例读入侧必须点名运行态解码键、且以判据段结尾：" + failure.getMessage(),
                failure.getMessage().trim().endsWith(
                    "exceeds the decode limit of 8192 (bound by maxDecompressedTileEntityPayloadBytes (8192))"
                        + "; raise the limit or shrink the blueprint"));

            // 阈值必须真的跟着运行态走（不是"总能拒"）：放宽到恰好等于载荷长度 ⇒ 相等边界必须放行
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) overLimit.length);
            ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, overLimit));
        } finally {
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            assertEquals("本用例改过运行态解码键，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
        }
    }

    /**
     * <b>写出侧字节预算的相等边界是包含的</b>：{@code payload.length == budget} 必须放行。
     *
     * <p>为什么需要它：把 {@code requireWithinStorageBudget} 的 {@code >} 改成 {@code >=} 此前
     * <b>无人响应</b>——独立审查实测全类 28 用例全绿，而语义已经移位（恰好卡在预算上的载荷从"放行"
     * 变成"拒收"）。预算的两个来源各压一次：构造器（固定实例）与运行态 wire 键。</p>
     */
    @Test
    public void zzWriteByteBudgetAdmitsPayloadsExactlyAtTheLimit() throws Exception {
        NBTTagCompound nbt = sample("test:te_exact_budget");
        nbt.setByteArray("Pad", new byte[4096]);
        int exact = payload(nbt).length;

        // (a) 预算由构造器绑住（运行态 wire 远大于它）
        assertEquals("固定实例的写出预算恰好等于载荷长度时必须放行",
            exact, new MinecraftTileEntityDataAdapter(16, exact).encodeForStorage(nbt).getPayload().length);
        assertThrows("少一字节必须拒收（否则上面的放行断言可能是空跑）",
            MalformedBlueprintException.class,
            () -> new MinecraftTileEntityDataAdapter(16, exact - 1).encodeForStorage(nbt));

        // (b) 预算由运行态 wire 键绑住（实例给足解码上限）
        long originalWire = runtimeWireLimit();
        try {
            setRuntimeWireLimit(exact);
            assertEquals("运行态 wire 恰好等于载荷长度时必须放行",
                exact, new MinecraftTileEntityDataAdapter(16, 8 * 1024 * 1024)
                    .encodeForStorage(nbt).getPayload().length);
            setRuntimeWireLimit(exact - 1L);
            assertThrows("运行态 wire 少一字节必须拒收",
                MalformedBlueprintException.class,
                () -> new MinecraftTileEntityDataAdapter(16, 8 * 1024 * 1024).encodeForStorage(nbt));
        } finally {
            setRuntimeWireLimit(originalWire);
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
        }
    }

    /**
     * <b>深度判据的相等边界是包含的</b>：{@code depth == maxDepth} 必须放行、少一层必须拒收；
     * 能到达该判据的两个入口（显式重载与固定实例）各钉一次。
     *
     * <p>为什么需要它：把 {@code NbtDepthScanner} 的 {@code depth > maxDepth} 改成 {@code >=}（收紧）
     * 或 {@code depth > maxDepth + 1}（放宽）此前<b>两代都无人响应</b>（独立审查实测 28 用例全绿），
     * 改变的是"上限含不含等于"这个对外可见的语义。深度口径见 {@code NbtDepthScanner}：根 tag 为第 1 层，
     * 每进一层 compound / list 加 1，因此 {@code deep(id, L)} 的深度是 {@code L + 1}。</p>
     *
     * <p><b>刻意不写"多一层必须放行"</b>：独立审查的删除实验指出它是结构性恒真——任何会拒
     * {@code depth + 1} 的过度收紧必然先拒 {@code depth}，已被第一条断言接住；留着只会让用例看起来
     * 比实际更能鉴别。</p>
     */
    @Test
    public void aaaDepthLimitIsInclusiveNotOffByOne() throws IOException {
        int levels = 12;
        int depth = levels + 1;
        byte[] deepPayload = payload(deep("test:te_depth_edge", levels));
        assertTrue("前置：本例只压深度，载荷字节远小于字节上限", deepPayload.length < 4096);

        // 显式重载入口（调用方传参）
        ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, deepPayload), depth, 1024 * 1024);
        assertThrows("上限比真实深度少一层必须拒收（否则放行断言可能是空跑）",
            MalformedBlueprintException.class,
            () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, deepPayload), depth - 1, 1024 * 1024));

        // 固定实例入口：同一份载荷、同一口径（独立审查的 RD13 变异只改这一支，两代皆存活）
        new MinecraftTileEntityDataAdapter(depth, 1024 * 1024).validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, deepPayload));
        assertThrows("固定实例的深度上限少一层同样必须拒收",
            MalformedBlueprintException.class,
            () -> new MinecraftTileEntityDataAdapter(depth - 1, 1024 * 1024)
                .validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, deepPayload)));
    }

    /**
     * <b>采集全路径必须真的调用采集期插件</b>——{@code capture} 里 {@code applyCaptureCodec(nbt)} 这行接线。
     *
     * <p>为什么需要它：{@code b} 只直接调接缝、{@code l} 只压"插件产出过预算"、{@code n} 只压
     * capture → encodeForStorage 的预算接线；把 {@code capture} 里那一行换回 {@code nbt} 时全类 28 用例
     * <b>全绿</b>（独立审查实测）——"插件在采集期被调用"在生产入口上没有任何防线，插件可以静默失效。</p>
     */
    @Test
    public void bbbCapturePathRunsTheCaptureCodec() throws IOException {
        TileEntityCodecs.register(Collections.singletonList(CAPTURE_WIRING_ENTITY_ID),
            new RecordingCodec("test:te-capture-wiring-plugin", true, false));

        NBTTagCompound stored = new NBTTagCompound();
        stored.setString("id", CAPTURE_WIRING_ENTITY_ID);
        stored.setInteger("Payload", 7);
        ComponentData captured = new MinecraftTileEntityDataAdapter()
            .capture(new StubWorld(new NbtBackedTileEntity(stored)), 1, 2, 3);

        NBTTagCompound decoded = readNbt(captured.getPayload());
        assertEquals("插件在采集期的产出必须出现在载荷里（否则 capture 没接上扩展点）",
            1, decoded.getInteger("Normalized"));
        assertEquals("实体身份不得被核心改变", CAPTURE_WIRING_ENTITY_ID, decoded.getString("id"));
    }

    /**
     * <b>读入字节的相等边界在每个入口都包含，且读入侧不看运行态 wire 键</b>。
     *
     * <p>为什么需要它：{@code yy} 只钉住"无参实例 + 收紧侧"（{@code >} 改 {@code >=}），独立审查的矩阵里
     * 仍有四个空格子——① 放宽侧（{@code payload.length - 1 > max}：多放行 1 字节）两代全绿；
     * ② 固定实例 × 相等边界（只把该支的读入阈值 -1）两代全绿；③ 显式重载 × 相等边界（传
     * {@code max - 1} 而消息仍打原值）两代全绿；④ 显式重载 × 错误绑定运行态 wire（在调用方传参上再取
     * {@code min(wire, …)}）两代全绿。读入侧的口径是"只按解码上限、不看 wire"（{@code ss} 从放行侧钉过
     * 一半），这里把四个格子一次补齐：每个入口都断言"相等放行、多一字节拒收"，再把 wire 压到远小于载荷。</p>
     */
    @Test
    public void cccReadByteLimitIsInclusiveOnEveryEntryAndIgnoresWire() throws Exception {
        byte[] probe = payload(paddedSkull(4096));
        int limit = probe.length;
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        long originalWire = runtimeWireLimit();
        try {
            // ① 无参实例：相等放行、多一字节拒收（放宽侧边界）
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) limit);
            ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe));
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) limit - 1);
            assertThrows("比上限多一字节必须拒收（放宽侧边界：payload.length - 1 > max 会放行它）",
                MalformedBlueprintException.class, () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe)));

            // ② 固定实例：相等放行、多一字节拒收（"只把该支阈值 -1"的变异在这里被接住）
            new MinecraftTileEntityDataAdapter(16, limit).validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe));
            assertThrows("固定实例的读入上限多一字节必须拒收",
                MalformedBlueprintException.class,
                () -> new MinecraftTileEntityDataAdapter(16, limit - 1).validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe)));

            // ③ 显式重载：相等放行、多一字节拒收
            ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe), 16, limit);
            assertThrows("调用方传参的读入上限多一字节必须拒收",
                MalformedBlueprintException.class,
                () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe), 16, limit - 1));

            // ④ 读入侧不看运行态 wire 键：把它压到远小于载荷，显式重载与大阈值仍必须放行
            setRuntimeWireLimit(64L);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) limit);
            ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe), 16, limit);
        } finally {
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            setRuntimeWireLimit(originalWire);
            assertEquals("本用例改过运行态解码键，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
        }
    }

    /**
     * <b>静态变换路径的写出字节预算：按运行态的 wire 与解码两个键、相等边界包含、来源文案如实</b>。
     *
     * <p>为什么需要它：{@code p} 只钉住"8 MiB 产出被拒"这一个结果，独立审查的矩阵里静态变换这一行有
     * 四个空格子——① wire 键读取被换成常量（WB9）两代全绿；② 丢掉 {@code min} 里解码键那一半（WB21）
     * 两代全绿；③ 预算 -1（WB6）两代全绿；④ 绑定制被换成假的"固定实例"文案（WB10）两代全绿。
     * 这里用两种产出量级补齐：可控产出（{@code paddedSkull} 经变换只改 Rot 的字节值、长度与入参同阶）
     * 压 wire 键 / 相等边界 / 文案，8 MiB 产出（{@code overWireSkull}）压 {@code min} 的解码键那一半。</p>
     */
    @Test
    public void eeeStaticTransformWriteBudgetFollowsTheRuntimeKeysAtItsBoundary() throws Exception {
        long originalWire = runtimeWireLimit();
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        NBTTagCompound input = paddedSkull(64 * 1024);
        try {
            // 先让两侧都宽松，量出这条静态路径的真实产出长度
            setRuntimeWireLimit(8L * 1024 * 1024);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 8L * 1024 * 1024);
            int produced = MinecraftTileEntityDataAdapter
                .transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(input)), 0, 1).getPayload().length;
            // 产出与入参逐字节等长（变换只改 Rot 的取值）：下界写成入参长度，避免"64 KiB + 46 字节余量"
            // 这种紧边（独立审查指出原写法余量只有 46 字节）
            assertTrue("前置：产出与入参同阶且远小于两侧上限",
                produced >= payload(input).length && produced < 8 * 1024 * 1024);

            // ① 相等边界：预算恰好等于产出时必须放行（"预算 -1"的变异在这里被接住）
            setRuntimeWireLimit(produced);
            assertEquals("静态路径的写出预算恰好等于产出时必须放行", produced,
                MinecraftTileEntityDataAdapter.transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(input)), 0, 1)
                    .getPayload().length);

            // ② wire 键收紧：按运行态 wire 拒，且文案点名该键（"wire 读改成常量"的变异在这里被接住）
            setRuntimeWireLimit((long) produced - 4096);
            MalformedBlueprintException overWire = assertThrows("静态路径必须在运行态 wire 之下拒收",
                MalformedBlueprintException.class,
                () -> MinecraftTileEntityDataAdapter.transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(input)), 0, 1));
            assertTrue("静态路径写出侧必须点名运行态 wire 键且以判据段结尾：" + overWire.getMessage(),
                overWire.getMessage().trim().endsWith(
                    "payload byte limit of " + (produced - 4096) + " (bound by maxTileEntityPayloadBytes ("
                        + (produced - 4096) + ")); raise the limit or shrink the blueprint"));

            // ③ 丢掉 min 里解码键那一半：wire 放宽、解码键更小 ⇒ 必须按两键较小者拒（8 MiB 产出）
            setRuntimeWireLimit(16L * 1024 * 1024);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 4L * 1024 * 1024);
            MalformedBlueprintException overDecode = assertThrows("静态路径必须按两键较小者拒收",
                MalformedBlueprintException.class,
                () -> MinecraftTileEntityDataAdapter.transformSkull(
                    new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(overWireSkull())), 0, 1));
            assertTrue("此时绑定项应是运行态解码键：" + overDecode.getMessage(),
                overDecode.getMessage().trim().endsWith(
                    "payload byte limit of 4194304"
                        + " (bound by maxDecompressedTileEntityPayloadBytes (4194304))"
                        + "; raise the limit or shrink the blueprint"));
        } finally {
            setRuntimeWireLimit(originalWire);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
            assertEquals("本用例改过运行态解码键，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
        }
    }

    /**
     * <b>静态变换入口的读入字节相等边界</b>（收紧侧与放宽侧都钉）。
     *
     * <p>为什么需要它：{@code ccc} 覆盖了无参 / 固定实例 / 显式重载三个入口，但<b>静态变换入口</b>的读入
     * 字节相等边界两代全绿——独立审查的 S15（载荷恰等于运行态解码上限时被拒）在 HEAD 与父提交都没有
     * 响应；{@code pp} 只能抓"阈值 ≠ 运行态值"（消息里的数字），抓不到"相等时该放行却拒"。
     * 受限字段读取仅检查读入预算；任何组件重编码（含恒等）另需检查存储预算。</p>
     *
     * <p><b>重叠覆盖（不要读成唯一防线）</b>：函数体里"把运行态 wire 压到 64"只证明该入口不看 wire；
     * 独立审查的隔离变异实测，同一个变异在<b>引入本条之前的提交</b>上已被 {@code eee} 杀掉。
     * 本条真正<b>唯一承重</b>的是"相等放行"与"多一字节拒收"那两块（两块互不替代，已逐块删除验证）。</p>
     */
    @Test
    public void fffFieldReadByteLimitIsInclusiveAndTransformAlsoChecksStorage() throws Exception {
        byte[] probe = payload(paddedSkull(4096));
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        long originalWire = runtimeWireLimit();
        try {
            // 顺带证明静态读入侧不看运行态 wire 键
            setRuntimeWireLimit(64L);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) probe.length);
            ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe);
            new MinecraftTileEntityDataAdapter().readFields(data);
            // 组件重编码（含恒等）要判写出预算，不能沿用旧头颅提前返回绕过 wire。
            assertThrows(MalformedBlueprintException.class, () -> MinecraftTileEntityDataAdapter.transformSkull(data, null, null));
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", (long) probe.length - 1);
            assertThrows("静态变换读入侧多一字节必须拒收（放宽侧：payload.length - 1 > max 会放行它）",
                MalformedBlueprintException.class,
                () -> MinecraftTileEntityDataAdapter.transformSkull(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, probe), null, null));
        } finally {
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            setRuntimeWireLimit(originalWire);
            assertEquals("本用例改过运行态解码键，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
        }
    }

    /**
     * <b>深度上限的来源可分辨：运行态键不是出厂默认时，"把阈值写成常量 16"必须被抓住</b>。
     *
     * <p>为什么需要它：本类 {@code @BeforeClass} 把运行态 {@code maxNbtDepth} 钉在出厂默认 16，于是
     * "把某条路径的深度阈值换成常量 16"与"读运行态"<b>结果完全相同</b>——独立审查的三个常量变异
     * （无参读入 / 无参写出（采集全路径）/ 静态写出）在两代都全绿。这里把运行态调到<b>非默认的 7</b>，
     * 再让同一份载荷分别走三条路径：常量变异会因阈值变宽（16 > 7）而放行，断言随即失败。</p>
     *
     * <p>顺带压住<b>写出深度 × 固定实例 × 相等边界</b>（独立审查记为 G8：此前没有任何用例构造过
     * "写出深度恰等于上限"的场景，{@code uu(d)} 是 12 对 8 的超限用例）。</p>
     *
     * <p><b>承重与重叠（独立审查的定点删除实验）</b>：(a)(b)(c)(d) 四块<b>各自唯一承重</b>，
     * (d) 更是 G8 的唯一防线；但三条路径上的<b>文案断言</b>与 {@code xx}/{@code oo}/{@code uu}/{@code vv}
     * 重叠（把深度来源改成 {@code the server limit of N} 时那些用例同样失败），两条 {@code finally}
     * 还原断言则与类级 {@code @After} 重叠（本地诊断价值仍在，不是假防线）。
     * 另：本批提交信息里"G3→aaa+ggg+uu"是<b>宽形状</b>常量替换（{@code decode()} 整体恒 16）的杀手集合；
     * 写成逐路径窄变异时，三条常量变异<b>各只被本条对应的那一块杀</b>（aaa/uu 不响应）。</p>
     */
    @Test
    public void gggDepthLimitSourceIsDistinguishableFromTheDefaultAndFixedWriteEdge() throws Exception {
        Number originalDepth = runtimeNumberField("maxNbtDepth");
        long originalWire = runtimeWireLimit();
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        int tight = 7;   // 刻意不等于出厂默认 16：否则"常量 16"与运行态同值、不可分辨
        try {
            setRuntimeNumberField("maxNbtDepth", (long) tight);
            setRuntimeWireLimit(8L * 1024 * 1024);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 8L * 1024 * 1024);
            String expected = "exceeds the depth limit of " + tight + " (bound by maxNbtDepth (" + tight + "))"
                + "; lower that limit to tighten it or shrink the blueprint";

            // (a) 无参实例读入侧：深度 tight+1 的载荷
            MalformedBlueprintException readFailure = assertThrows("无参读入侧必须按运行态深度键判",
                MalformedBlueprintException.class,
                () -> ADAPTER.validate(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(deep("test:te_depth_src_read", tight)))));
            assertTrue("无参读入侧必须点名运行态深度键：" + readFailure.getMessage(),
                readFailure.getMessage().trim().endsWith(expected));

            // (b) 无参实例写出侧（采集全路径：探针实体原样吐出深 NBT）
            MalformedBlueprintException captureFailure = assertThrows("采集写出侧必须按运行态深度键判",
                MalformedBlueprintException.class,
                () -> ADAPTER.capture(new StubWorld(
                    new NbtBackedTileEntity(deep("test:te_depth_src_capture", tight))), 0, 0, 0));
            assertTrue("采集写出侧必须点名运行态深度键：" + captureFailure.getMessage(),
                captureFailure.getMessage().trim().endsWith(expected));

            // (c) 静态变换写出侧：入参浅（深度 2），插件产出深度 tight+4 ⇒ 落在 (tight, 出厂默认] 之间
            MalformedBlueprintException staticFailure = assertThrows("静态写出侧必须按运行态深度键判",
                MalformedBlueprintException.class,
                () -> MinecraftTileEntityDataAdapter.transformSkull(
                    new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload(skullNbt(tight + 3))), 0, 1));
            assertTrue("静态写出侧必须点名运行态深度键：" + staticFailure.getMessage(),
                staticFailure.getMessage().trim().endsWith(expected));

            // (d) 写出深度 × 固定实例 × 相等边界：等于上限放行、少一层拒收
            NBTTagCompound edge = deep("test:te_depth_edge_write", tight);
            assertTrue("固定实例的写出深度恰好等于载荷深度时必须放行",
                new MinecraftTileEntityDataAdapter(tight + 1, 8 * 1024 * 1024)
                    .encodeForStorage(edge).getPayload().length > 0);
            assertThrows("固定实例的写出深度少一层必须拒收",
                MalformedBlueprintException.class,
                () -> new MinecraftTileEntityDataAdapter(tight, 8 * 1024 * 1024).encodeForStorage(edge));
        } finally {
            setRuntimeNumberField("maxNbtDepth", originalDepth.longValue());
            setRuntimeWireLimit(originalWire);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            assertEquals("本用例改过运行态深度键，finally 必须还原", originalDepth.longValue(),
                runtimeNumberField("maxNbtDepth").longValue());
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
        }
    }

    /**
     * <b>写出字节 × 无参实例（＝仓内三条生产构造点用的形态）× 相等边界</b>。
     *
     * <p>为什么需要它：{@code zz} 覆盖的是"固定实例"与"固定实例 ＋ 运行态 wire 绑住"两种预算来源；
     * 无参实例的写出方向此前只有 {@code rr}/{@code q} 的超限用例，<b>没有"恰好等于预算"的断言</b>——
     * 独立审查的伪造型变异（只把<b>非固定实例</b>那一支的比较移位 ±1 字节、报错文案仍打印真值）
     * 在<b>本条引入之前</b>（{@code c0c3ce9}）与再前一代上都存活——引入本条后即被本条杀掉，
     * 所以别写成"在 HEAD 上存活"（那是本条自己的提交）。本条的"相等放行"与"少一字节拒收"即为此而设。</p>
     */
    @Test
    public void hhhNoArgWriteByteBudgetIsInclusiveAtItsBoundary() throws Exception {
        long originalWire = runtimeWireLimit();
        long originalDecode = runtimeLongField("maxDecompressedTileEntityPayloadBytes");
        NBTTagCompound nbt = sample("test:te_noarg_write_edge");
        nbt.setByteArray("Pad", new byte[4096]);
        int exact = payload(nbt).length;
        try {
            // 预算由运行态 wire 绑住（解码键给足，避免"两键较小者"落在别处）
            setRuntimeWireLimit(exact);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", 8L * 1024 * 1024);
            assertEquals("无参实例的写出预算恰好等于载荷长度时必须放行", exact,
                ADAPTER.encodeForStorage(nbt).getPayload().length);

            setRuntimeWireLimit((long) exact - 1);
            assertThrows("无参实例的写出预算少一字节必须拒收",
                MalformedBlueprintException.class, () -> ADAPTER.encodeForStorage(nbt));
        } finally {
            setRuntimeWireLimit(originalWire);
            setRuntimeLongField("maxDecompressedTileEntityPayloadBytes", originalDecode);
            assertEquals("本用例改过运行态 wire，finally 必须还原", originalWire, runtimeWireLimit());
            assertEquals("本用例改过运行态解码键，finally 必须还原", originalDecode,
                runtimeLongField("maxDecompressedTileEntityPayloadBytes"));
        }
    }

    /**
     * 产出 8 MiB：超出运行态 wire / 存储上限（默认 1 MiB），<b>也</b>超出解码上限（默认 4 MiB）——
     * 但解码判据只看<b>入参</b> payload（几十字节），所以这份产出只可能被写出预算那一行拦下。
     */
    private static NBTTagCompound overWireSkull() {
        return skullNbt(false, true, false);
    }

    private static NBTTagCompound skullNbt(boolean migrate, boolean inflateOverWire) {
        return skullNbt(migrate, inflateOverWire, false);
    }

    private static NBTTagCompound skullNbt(boolean migrate, boolean inflateOverWire, boolean deepen) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Skull");
        nbt.setByte("SkullType", (byte) 1);
        nbt.setByte("Rot", (byte) 0);
        if (migrate) {
            nbt.setInteger("QzMigrate", 1);
        }
        if (inflateOverWire) {
            nbt.setInteger("QzInflateOverWire", 1);
        }
        if (deepen) {
            nbt.setInteger("QzDeepen", 1);
        }
        return nbt;
    }

    /**
     * 带"参数化加深"触发字段的头颅载荷：插件按 {@code QzDeepenTo} 的值加那么多层 compound。
     *
     * <p><b>深度口径（独立审查探针逐值实测）</b>：取值 ≥ 1 时产出深度 = 取值 + 1（0→2 不成立，
     * 因为载荷本身已有根层与字段层）；取值 0 或缺该字段时产出深度恒为 <b>2</b>（与不带触发字段的
     * 头颅载荷相同）。调用方按"取值 ≥ 1"使用即可——本类只用 {@code tight + 3} 这种正值。</p>
     *
     * <p>用途：构造落在"运行态深度键（非默认值）"与"出厂默认 16"之间的产出——把阈值写成常量 16
     * 的变异会因放宽而放行，从而被抓住。</p>
     */
    private static NBTTagCompound skullNbt(int deepenLevels) {
        NBTTagCompound nbt = skullNbt(false, false, false);
        nbt.setInteger("QzDeepenTo", deepenLevels);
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
        @Override public TileEntityCodec bind() { return this; }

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
        @Override public TileEntityCodec bind() { return this; }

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
        @Override public TileEntityCodec bind() { return this; }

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
     * 原样吐出构造期给定 NBT 的探针实体（映射到 {@link #NBT_BACKED_ENTITY_ID}）。
     *
     * <p>用它而不是改 {@link ProbeTileEntity}：后者用固定字段生成载荷，{@code writeToNBT} 由基类实现，
     * 想在采集侧造出"深嵌套"就得改它的字段结构；这里直接持有 NBT，语义最直白。</p>
     */
    public static final class NbtBackedTileEntity extends TileEntity {

        private NBTTagCompound stored = new NBTTagCompound();

        /**
         * 原版 {@code createAndLoadEntity} 要求已映射的实体类有无参构造——本类在静态块里映射过。
         *
         * <p><b>机制如实写法</b>（独立审查探针实测）：缺无参构造时 {@code Class.newInstance()} 抛的是
         * {@code InstantiationException}（{@code NoSuchMethodException} 只是它的 cause）；
         * {@code createAndLoadEntity} 打出 WARN（{@code Skipping BlockEntity with id …}）
         * <b>并把堆栈 printStackTrace 到 stderr</b>，然后<b>返回 null、不向上抛</b>——
         * 即"从 id 建实体"在该 id 上失败但不抛异常（<b>别写成"静默失败"</b>：日志里有 WARN 与堆栈）。
         * 补齐它是为了消除这个陷阱；当前用例只用写出方向。</p>
         */
        public NbtBackedTileEntity() {}

        private NbtBackedTileEntity(NBTTagCompound stored) {
            this.stored = stored;
        }

        @Override
        public void writeToNBT(NBTTagCompound target) {
            for (Object key : stored.func_150296_c()) {
                String name = (String) key;
                target.setTag(name, stored.getTag(name).copy());
            }
        }

        @Override
        public void readFromNBT(NBTTagCompound source) {
            // 本用例只用写出方向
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
        @Override public TileEntityCodec bind() { return this; }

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
            if (nbt.hasKey("QzDeepen")) {
                // 产出加深到超过任何正常深度上限：入参只有 2 层，所以读入侧不会先拒
                NBTTagCompound current = nbt;
                for (int i = 0; i < 40; i++) {
                    NBTTagCompound nested = new NBTTagCompound();
                    current.setTag("Deep", nested);
                    current = nested;
                }
            }
            if (nbt.hasKey("QzDeepenTo")) {
                // 参数化加深：产出深度 = 取值 + 1（根 1 层，每进一层 compound 加 1）
                NBTTagCompound cursor = nbt;
                int levels = nbt.getInteger("QzDeepenTo");
                for (int i = 0; i < levels; i++) {
                    NBTTagCompound nested = new NBTTagCompound();
                    cursor.setTag("DeepTo", nested);
                    cursor = nested;
                }
            }
            if (nbt.hasKey("QzInflateOverWire")) {
                // 8 MiB：超运行态 wire / 存储上限（默认 1 MiB），也超解码上限（4 MiB）——但解码判据
                // 只看入参 payload，这条产出因此专门用来压 transformSkull 的写出预算那一行
                nbt.setByteArray("InflatedOverWire", new byte[8 * 1024 * 1024]);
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
        @Override public TileEntityCodec bind() { return this; }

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
        @Override public TileEntityCodec bind() { return this; }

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
        @Override public TileEntityCodec bind() { return this; }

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
