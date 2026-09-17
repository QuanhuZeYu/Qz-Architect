package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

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
 * <p><b>本类不覆盖</b>：{@code apply} / {@code matches} 需要真实 {@code World}（构造一个够用的
 * {@code World} 子类不现实），"坐标由核心在解析后写入"这条不变量因此在纯 JVM 下<b>无证据</b>，
 * 需实机验证；这类边界如实登记，不用"读代码看起来对"冒充验证。</p>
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
            MalformedBlueprintException.class, () -> MinecraftTileEntityDataAdapter.encodeForStorage(huge));
        assertTrue("报错要说清是字节上限：" + failure.getMessage(),
            failure.getMessage().contains("exceeds the decompressed limit"));

        assertTrue("同一判据不得误伤正常载荷",
            MinecraftTileEntityDataAdapter.encodeForStorage(sample("test:te_small")).getPayload().length > 0);
    }

    /** 插件产出同样过这条判据：扩展点不能成为绕过预算的通道。 */
    @Test
    public void lPluginProducedPayloadIsCheckedBeforeStorage() throws IOException {
        TileEntityCodecs.register(Collections.singletonList("test:te_inflate"),
            new InflatingCodec("test:te-inflate-plugin"));

        NBTTagCompound captured = MinecraftTileEntityDataAdapter.applyCaptureCodec(sample("test:te_inflate"));

        assertThrows("插件产出必须过同一条预算判据",
            MalformedBlueprintException.class, () -> MinecraftTileEntityDataAdapter.encodeForStorage(captured));
    }

    /** 深度判据同样在采集侧生效（小载荷、深嵌套：字节上限不会先触发）。 */
    @Test
    public void mDeepPayloadIsRejectedBeforeStorage() {
        NBTTagCompound deep = deep("test:te_deep_storage", 30);

        assertThrows(MalformedBlueprintException.class,
            () -> MinecraftTileEntityDataAdapter.encodeForStorage(deep));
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
