package club.heiqi.qz_architect.blueprint.projection;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 投影的存档编解码（<b>自有二进制格式，与线上协议相互独立</b>）。
 *
 * <p><b>为什么不复用协议帧</b>：协议的字段是"跨端最小必要集"，存档的字段是"重建实体所需的全集"
 * （容器内容、进度、幂等批次号都只存在于服务端）。让两者共用一种格式，等于让任何一次线上字段调整
 * 都变成存档布局变更；两套定义各自独立、互不牵连。</p>
 *
 * <p><b>未发布期间只有一套权威定义；版本不符即不合法</b>：解码只承认当前 {@link #VERSION}。没有"格式只做
 * 加法"、没有"旧文件照旧能读"、没有升级补算——不符合当前定义的文件由存储层<b>保留原路径、拒绝加载</b>
 * （见 {@link UnsupportedProjectionVersionException}）。投影是玩家资产，而拒收正是为了不让任何一份旧档
 * 被悄悄当成新档读出来。</p>
 *
 * <p><b>为什么不用 NBT</b>：NBT 会把 MC 类型拖进核心包（{@code Projection} 与容器都是 MC 无关的），
 * 而这里需要的只是"若干标量 + 一段字节 + 一张表"，自有格式反而更短且能对所有长度做上界校验。</p>
 *
 * <p><b>损坏即拒绝</b>：任何越界、未知码、长度不符都抛 {@link IOException}，由存储层按
 * "隔离旧文件 + 跳过"处理。<b>版本不符是另一类</b>：它抛 {@link UnsupportedProjectionVersionException}
 * （文件本身没有损坏，只是不属于当前这一套权威定义），存储层据此保留原路径、拒绝加载。
 * 投影是玩家资产，<b>不做"尽量读出能读的部分"</b>——半份投影比没有投影更危险
 * （它会被当成真的投影继续建造）。</p>
 */
public final class ProjectionCodec {

    private static final int MAGIC = 0x515A504A; // QZPJ
    /**
     * 唯一权威存档布局；与 wire 版本独立。v3 冻结全域层序、预算、实际供入与终结责任；
     * v4 追加库存转移责任段（状态、来源、键、目标代、原因与返还）。
     * 版本必须先于任何正文解析，旧版不迁移、不试读；后续状态只追加码，已有码永不重用。
     */
    private static final int VERSION = 4;
    private static final int MAX_TEXT_BYTES = 4096;
    /** NBT 二进制指纹可能长于普通文本，其长度由无符号 short 封顶。 */
    private static final int MAX_FINGERPRINT_BYTES = 65535;
    private static final int MAX_BUFFER_ENTRIES = 8192;

    private ProjectionCodec() {}

    public static byte[] encode(Projection projection) throws IOException {
        validateResponsibility(projection);
        byte[] qzbp = projection.getQzbp();
        if (qzbp.length == 0) {
            throw new IOException("Projection blueprint must not be empty");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        output.writeByte(VERSION);
        output.writeLong(projection.getId());
        writeText(output, projection.getOwnerId());
        writeText(output, projection.getOwnerName());
        output.writeInt(projection.getDimension());
        output.writeInt(projection.getOriginX());
        output.writeInt(projection.getOriginY());
        output.writeInt(projection.getOriginZ());
        RegionBounds bounds = projection.getBounds();
        // 存档尺寸仍是有符号 int；纯几何可表示更大区间，不能在这里静默缩窄。
        if (bounds != null && (bounds.sizeX() > Integer.MAX_VALUE || bounds.sizeY() > Integer.MAX_VALUE
            || bounds.sizeZ() > Integer.MAX_VALUE)) {
            throw new IOException("Projection bounds exceed save dimension range");
        }
        output.writeByte(bounds == null ? 0 : 1);
        // 缺框仍是当前格式域内的合法未知；固定宽度空位必须全零，不混入隐藏作用域。
        output.writeInt(bounds == null ? 0 : bounds.minX());
        output.writeInt(bounds == null ? 0 : bounds.minY());
        output.writeInt(bounds == null ? 0 : bounds.minZ());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeX());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeY());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeZ());
        output.write(projection.getTransform().toByteArray());
        output.writeByte(projection.getLayer().getAxis());
        output.writeByte(directionCode(projection.getLayer().getDirection()));
        output.writeByte(projection.getMode().getCode());
        output.writeByte(projection.isForce() ? 1 : 0);
        output.writeByte(stateCode(projection.getState()));
        output.writeLong(projection.getDone());
        output.writeLong(projection.getTotal());
        // 旧 FILL 的批次仍独立保存；新请求字段在业务切换前不影响它。
        output.writeLong(projection.getLastBatchId());
        output.writeLong(projection.getCreatedAtMillis());
        Map<MaterialIdentity, Long> buffer = new LinkedHashMap<MaterialIdentity, Long>();
        for (MaterialBuffer.Entry entry : projection.getBuffer().entries()) {
            buffer.put(entry.getKey(), Long.valueOf(entry.getAmount()));
        }
        writeAmounts(output, buffer, "container");
        Map<MaterialRequirement, Long> manifest = new LinkedHashMap<MaterialRequirement, Long>();
        for (MaterialManifest.Entry entry : projection.getManifest().entries()) {
            manifest.put(entry.getKey(), Long.valueOf(entry.getNeed()));
        }
        writeRequirements(output, manifest);
        BudgetSnapshot budget = projection.getBudget();
        output.writeByte(budgetCode(budget.getStatus()));
        output.writeLong(budget.getGeneration());
        writeText(output, budget.getIdentity());
        output.writeLong(budget.getScannedPrefix());
        output.writeLong(budget.getExpectedVolume());
        writeAmounts(output, projection.getSuppliedTotals(), "supplied totals");
        output.writeLong(projection.getLastSupplyRequestId());
        output.writeLong(projection.getLastBuildRequestId());
        output.writeLong(projection.getLastRemoveRequestId());
        output.writeByte(projection.isBuildAccepted() ? 1 : 0);
        writeText(output, projection.getClosingRecipient());
        output.writeLong(projection.getClosingRequestId());
        writeAmounts(output, projection.getClosingOpeningBalance(), "closing opening balance");
        writeLedger(output, projection.getInventoryLedger().records());
        // 蓝图始终放最后；精确长度校验同时拒绝截断与尾随字节。
        output.writeInt(qzbp.length);
        output.write(qzbp);
        output.flush();
        return bytes.toByteArray();
    }

    public static Projection decode(byte[] data) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(data));
        if (input.readInt() != MAGIC) {
            throw new IOException("Projection file magic does not match");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            throw new UnsupportedProjectionVersionException(version, VERSION);
        }
        try {
            return decodeBody(input);
        } catch (IllegalArgumentException | ArithmeticException failure) {
            // 所有模型守卫失败（含计数合计溢出）都是文件损坏，统一交给存储层隔离，不能漏成半份投影。
            throw new IOException("Invalid projection field", failure);
        }
    }

    private static Projection decodeBody(DataInputStream input) throws IOException {
        long id = input.readLong();
        String ownerId = readText(input);
        String ownerName = readText(input);
        int dimension = input.readInt();
        int originX = input.readInt();
        int originY = input.readInt();
        int originZ = input.readInt();
        boolean hasBox = readFlag(input, "box");
        int boxMinX = input.readInt();
        int boxMinY = input.readInt();
        int boxMinZ = input.readInt();
        int boxSizeX = input.readInt();
        int boxSizeY = input.readInt();
        int boxSizeZ = input.readInt();
        RegionBounds bounds = null;
        if (hasBox) {
            bounds = RegionBounds.at(boxMinX, boxMinY, boxMinZ, boxSizeX, boxSizeY, boxSizeZ);
        } else if (boxMinX != 0 || boxMinY != 0 || boxMinZ != 0 || boxSizeX != 0 || boxSizeY != 0 || boxSizeZ != 0) {
            throw new IOException("Unknown projection box must have zero placeholders");
        }
        byte[] matrix = new byte[9];
        input.readFully(matrix);
        OrthogonalTransform transform = OrthogonalTransform.decode(matrix);
        LayerOrder layer = new LayerOrder(input.readUnsignedByte(), directionOf(input.readUnsignedByte()));
        PlacementMode mode = PlacementMode.fromCode(input.readUnsignedByte());
        boolean force = readFlag(input, "force");
        ProjectionState state = stateOf(input.readUnsignedByte());
        long done = input.readLong();
        long total = input.readLong();
        long lastBatchId = input.readLong();
        long createdAt = input.readLong();
        Map<MaterialIdentity, Long> buffer = readAmounts(input, "container");
        Map<MaterialRequirement, Long> manifest = readRequirements(input);
        BudgetSnapshot budget = new BudgetSnapshot(
            budgetOf(input.readUnsignedByte()), input.readLong(), readText(input), input.readLong(), input.readLong());
        Map<MaterialIdentity, Long> supplied = readAmounts(input, "supplied totals");
        long lastSupplyRequestId = input.readLong();
        long lastBuildRequestId = input.readLong();
        long lastRemoveRequestId = input.readLong();
        boolean buildAccepted = readFlag(input, "build accepted");
        String closingRecipient = readText(input);
        long closingRequestId = input.readLong();
        Map<MaterialIdentity, Long> openingBalance = readAmounts(input, "closing opening balance");
        List<SettlementRecord> ledger = readLedger(input, id);
        int qzbpLength = input.readInt();
        if (qzbpLength <= 0 || qzbpLength != input.available()) {
            throw new IOException("Projection blueprint byte length does not match the file");
        }
        byte[] qzbp = new byte[qzbpLength];
        input.readFully(qzbp);
        Projection projection = new Projection(id, ownerId, ownerName, dimension, originX, originY, originZ,
            transform, layer, mode, force, qzbp, createdAt);
        projection.setBounds(bounds);
        projection.setState(state);
        projection.setProgress(done, total);
        projection.setLastBatchId(lastBatchId);
        for (Map.Entry<MaterialIdentity, Long> entry : buffer.entrySet()) {
            projection.getBuffer().deposit(entry.getKey(), entry.getValue().longValue());
        }
        projection.restoreBudget(budget, manifest);
        projection.setSuppliedTotals(supplied);
        projection.setLastSupplyRequestId(lastSupplyRequestId);
        projection.setLastBuildRequestId(lastBuildRequestId);
        projection.setLastRemoveRequestId(lastRemoveRequestId);
        projection.setBuildAccepted(buildAccepted);
        projection.setClosing(closingRecipient, closingRequestId, openingBalance);
        for (SettlementRecord record : ledger) {
            projection.getInventoryLedger().restore(record);
        }
        validateResponsibility(projection);
        return projection;
    }

    private static void validateResponsibility(Projection projection) throws IOException {
        if ((projection.getState() == ProjectionState.CLOSING) != !projection.getClosingRecipient().isEmpty()) {
            throw new IOException("Closing state and responsibility must be present together");
        }
        if (projection.getState() == ProjectionState.CLOSING) {
            // 期初余额是重放之后的 B；仍有未尝试、尝试中或未入账返还时冻结的责任就不完整。
            if (projection.getInventoryLedger().requiresReplay()) {
                throw new IOException("Closing responsibility was frozen before inventory replay");
            }
            for (MaterialBuffer.Entry entry : projection.getBuffer().entries()) {
                Long opening = projection.getClosingOpeningBalance().get(entry.getKey());
                if (opening == null || entry.getAmount() > opening.longValue()) {
                    throw new IOException("Closing debt exceeds its frozen responsibility");
                }
            }
        }
    }

    /** 持久化码显式冻结：删除状态时保留编码空位，不压缩编号或复用旧码。 */
    public static int stateCode(ProjectionState state) {
        switch (state) {
            case MARKED:
                return 0;
            case BUILDING:
                return 1;
            case COMPLETE:
                return 2;
            case SUPPLYING:
                return 5;
            case CLOSING:
                return 6;
            default:
                throw new IllegalArgumentException("Unmapped projection state: " + state);
        }
    }

    public static ProjectionState stateOf(int code) throws IOException {
        switch (code) {
            case 0:
                return ProjectionState.MARKED;
            case 1:
                return ProjectionState.BUILDING;
            case 2:
                return ProjectionState.COMPLETE;
            case 5:
                return ProjectionState.SUPPLYING;
            case 6:
                return ProjectionState.CLOSING;
            default:
                throw new IOException("Unknown projection state code: " + code);
        }
    }

    /**
     * 库存责任段：条目数，随后每条依次为键、动作码、材料身份、来源（适配器 ID、契约、目标代）、
     * 扣款/已交付/无效果/未知四个计数、状态码、原因、返还额与未入账返还，最后是合法返回物
     * （存在标志；存在时为身份与每单位返回数）、返回物数额与未入账返回物。原样保存，解码逐条重验。
     */
    private static void writeLedger(DataOutputStream output, List<SettlementRecord> records) throws IOException {
        if (records.size() > PersistentInventoryLedger.MAX_TRANSFERS) {
            throw new IOException("Projection inventory ledger is too large: " + records.size());
        }
        output.writeInt(records.size());
        for (SettlementRecord record : records) {
            writeString(output, record.key().value(), PersistentInventoryLedger.MAX_KEY_BYTES);
            output.writeByte(actionCode(record.action()));
            writeKey(output, record.identity());
            writeString(output, record.origin().adapterId(), PersistentInventoryLedger.MAX_ORIGIN_BYTES);
            writeString(output, record.origin().contract(), PersistentInventoryLedger.MAX_ORIGIN_BYTES);
            output.writeLong(record.origin().targetGeneration());
            output.writeLong(record.chargedCount());
            output.writeLong(record.deliveredCount());
            output.writeLong(record.noEffectCount());
            output.writeLong(record.unknownCount());
            output.writeByte(settlementCode(record.state()));
            writeString(output, record.cause(), PersistentInventoryLedger.MAX_CAUSE_BYTES);
            output.writeLong(record.returnAmount());
            output.writeLong(record.unclaimedReturn());
            SettlementRecord.LegalReturn legal = record.legalReturn();
            output.writeByte(legal.isPresent() ? 1 : 0);
            if (legal.isPresent()) {
                writeKey(output, legal.identity());
                output.writeLong(legal.perUnit());
            }
            output.writeLong(record.legalReturnAmount());
            output.writeLong(record.unclaimedLegalReturn());
        }
    }

    private static List<SettlementRecord> readLedger(DataInputStream input, long projectionId) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > PersistentInventoryLedger.MAX_TRANSFERS) {
            throw new IOException("Projection inventory ledger size is out of range: " + count);
        }
        List<SettlementRecord> records = new ArrayList<SettlementRecord>(Math.min(count, 64));
        for (int index = 0; index < count; index++) {
            TransferKey key = TransferKey.of(readString(input, PersistentInventoryLedger.MAX_KEY_BYTES));
            InventoryAction action = actionOf(input.readUnsignedByte());
            MaterialIdentity identity = readKey(input);
            SettlementRecord.Origin origin = new SettlementRecord.Origin(
                readString(input, PersistentInventoryLedger.MAX_ORIGIN_BYTES),
                readString(input, PersistentInventoryLedger.MAX_ORIGIN_BYTES), input.readLong());
            long charged = input.readLong();
            long delivered = input.readLong();
            long noEffect = input.readLong();
            long unknown = input.readLong();
            SettlementState state = settlementOf(input.readUnsignedByte());
            String cause = readString(input, PersistentInventoryLedger.MAX_CAUSE_BYTES);
            long returnAmount = input.readLong();
            long unclaimedReturn = input.readLong();
            SettlementRecord.LegalReturn legal = readFlag(input, "legal return")
                ? SettlementRecord.LegalReturn.of(readKey(input), input.readLong())
                : SettlementRecord.LegalReturn.none();
            long legalAmount = input.readLong();
            long unclaimedLegal = input.readLong();
            records.add(new SettlementRecord(projectionId, key, action, identity, origin, charged, delivered,
                noEffect, unknown, state, cause, returnAmount, unclaimedReturn, legal, legalAmount, unclaimedLegal));
        }
        return records;
    }

    /** 只有 DELIVERY 会形成持久责任；码显式冻结。 */
    private static int actionCode(InventoryAction action) throws IOException {
        if (action == InventoryAction.DELIVERY) return 0;
        throw new IOException("Unpersisted inventory action: " + action);
    }

    private static InventoryAction actionOf(int code) throws IOException {
        if (code == 0) return InventoryAction.DELIVERY;
        throw new IOException("Unknown inventory action code: " + code);
    }

    private static int settlementCode(SettlementState state) {
        switch (state) {
            case RESERVED:
                return 0;
            case ATTEMPTING:
                return 1;
            case SETTLING:
                return 2;
            case SETTLED:
                return 3;
            case CANCELLED:
                return 4;
            default:
                throw new IllegalArgumentException("Unmapped settlement state: " + state);
        }
    }

    private static SettlementState settlementOf(int code) throws IOException {
        switch (code) {
            case 0:
                return SettlementState.RESERVED;
            case 1:
                return SettlementState.ATTEMPTING;
            case 2:
                return SettlementState.SETTLING;
            case 3:
                return SettlementState.SETTLED;
            case 4:
                return SettlementState.CANCELLED;
            default:
                throw new IOException("Unknown settlement state code: " + code);
        }
    }

    private static int directionCode(LayerOrder.Direction direction) {
        switch (direction) {
            case ASCENDING:
                return 0;
            case DESCENDING:
                return 1;
            default:
                throw new IllegalArgumentException("Unmapped layer direction: " + direction);
        }
    }

    private static LayerOrder.Direction directionOf(int code) throws IOException {
        switch (code) {
            case 0:
                return LayerOrder.Direction.ASCENDING;
            case 1:
                return LayerOrder.Direction.DESCENDING;
            default:
                throw new IOException("Unknown layer direction code: " + code);
        }
    }

    private static int budgetCode(BudgetStatus status) {
        switch (status) {
            case UNKNOWN:
                return 0;
            case PARTIAL:
                return 1;
            case VALID:
                return 2;
            case FAILED:
                return 3;
            default:
                throw new IllegalArgumentException("Unmapped budget status: " + status);
        }
    }

    private static BudgetStatus budgetOf(int code) throws IOException {
        switch (code) {
            case 0:
                return BudgetStatus.UNKNOWN;
            case 1:
                return BudgetStatus.PARTIAL;
            case 2:
                return BudgetStatus.VALID;
            case 3:
                return BudgetStatus.FAILED;
            default:
                throw new IOException("Unknown budget status code: " + code);
        }
    }

    private static boolean readFlag(DataInputStream input, String field) throws IOException {
        int flag = input.readUnsignedByte();
        if (flag != 0 && flag != 1) {
            throw new IOException("Projection " + field + " flag must be 0 or 1");
        }
        return flag == 1;
    }

    private static void writeAmounts(DataOutputStream output, Map<MaterialIdentity, Long> amounts, String field)
        throws IOException {
        if (amounts.size() > MAX_BUFFER_ENTRIES) {
            throw new IOException("Projection " + field + " entry count is too large: " + amounts.size());
        }
        output.writeInt(amounts.size());
        for (Map.Entry<MaterialIdentity, Long> entry : amounts.entrySet()) {
            if (entry.getValue().longValue() <= 0L) {
                throw new IOException("Projection " + field + " amount must be positive");
            }
            writeKey(output, entry.getKey());
            output.writeLong(entry.getValue().longValue());
        }
    }

    private static Map<MaterialIdentity, Long> readAmounts(DataInputStream input, String field) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_BUFFER_ENTRIES) {
            throw new IOException("Projection " + field + " entry count is out of range: " + count);
        }
        Map<MaterialIdentity, Long> amounts = new LinkedHashMap<MaterialIdentity, Long>();
        for (int index = 0; index < count; index++) {
            MaterialIdentity key = readKey(input);
            long amount = input.readLong();
            if (amount <= 0L || amounts.put(key, Long.valueOf(amount)) != null) {
                throw new IOException("Projection " + field + " has a non-positive amount or duplicate material key");
            }
        }
        return amounts;
    }

    private static void writeKey(DataOutputStream output, MaterialIdentity key) throws IOException {
        byte[] bytes = MaterialValueCodec.bytes(key);
        if (bytes.length > MAX_FINGERPRINT_BYTES) throw new IOException("Material identity exceeds projection field budget");
        output.writeInt(bytes.length); output.write(bytes);
    }

    private static MaterialIdentity readKey(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > MAX_FINGERPRINT_BYTES || length > input.available()) throw new IOException("Invalid material identity length");
        byte[] bytes = new byte[length]; input.readFully(bytes);
        DataInputStream value = new DataInputStream(new ByteArrayInputStream(bytes));
        MaterialIdentity identity = MaterialValueCodec.read(value);
        if (value.available() != 0 || !java.util.Arrays.equals(bytes,MaterialValueCodec.bytes(identity)))
            throw new IOException("Material identity is not canonical");
        return identity;
    }

    private static void writeRequirements(DataOutputStream out, Map<MaterialRequirement, Long> requirements) throws IOException {
        if (requirements.size() > MAX_BUFFER_ENTRIES) throw new IOException("Manifest is too large");
        out.writeInt(requirements.size());
        for (Map.Entry<MaterialRequirement, Long> entry : requirements.entrySet()) {
            if (entry.getValue() <= 0) throw new IOException("Manifest amount must be positive");
            MaterialRequirement requirement = entry.getKey();
            out.writeBoolean(requirement.isExact()); writeKey(out,requirement.sample());
            club.heiqi.qz_architect.blueprint.model.ContentId[] ids = requirement.requiredComponents();
            out.writeInt(ids.length);
            for (club.heiqi.qz_architect.blueprint.model.ContentId id : ids) writeText(out,id.toString());
            out.writeLong(entry.getValue());
        }
    }
    private static Map<MaterialRequirement, Long> readRequirements(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > MAX_BUFFER_ENTRIES) throw new IOException("Invalid manifest size");
        Map<MaterialRequirement, Long> requirements = new LinkedHashMap<MaterialRequirement, Long>();
        for (int i = 0; i < count; i++) {
            boolean exact = readFlag(in,"material requirement"); MaterialIdentity sample = readKey(in);
            int size = in.readInt();
            if (size < 0 || size > sample.getContent().getComponents().length || exact && size != 0)
                throw new IOException("Invalid required component count");
            club.heiqi.qz_architect.blueprint.model.ContentId[] ids = new club.heiqi.qz_architect.blueprint.model.ContentId[size];
            for (int n = 0; n < size; n++) {
                ids[n] = club.heiqi.qz_architect.blueprint.model.ContentId.parse(readText(in));
                if (n > 0 && ids[n - 1].compareTo(ids[n]) >= 0) throw new IOException("Noncanonical required component order");
            }
            MaterialRequirement requirement = exact ? MaterialRequirement.exact(sample) : MaterialRequirement.matching(sample,ids);
            long amount = in.readLong();
            if (amount <= 0 || requirements.put(requirement,amount) != null) throw new IOException("Invalid manifest entry");
        }
        return requirements;
    }

    private static void writeText(DataOutputStream output, String text) throws IOException {
        writeString(output, text, MAX_TEXT_BYTES);
    }

    private static void writeString(DataOutputStream output, String text, int maximum) throws IOException {
        ByteBuffer raw = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
        if (raw.remaining() > maximum) {
            throw new IOException("Projection text field is too long: " + raw.remaining());
        }
        byte[] data = new byte[raw.remaining()];
        raw.get(data);
        output.writeShort(data.length);
        output.write(data);
    }

    private static String readText(DataInputStream input) throws IOException {
        return readString(input, MAX_TEXT_BYTES);
    }

    private static String readString(DataInputStream input, int maximum) throws IOException {
        int length = input.readUnsignedShort();
        if (length > maximum) {
            throw new IOException("Projection text field is too long: " + length);
        }
        byte[] raw = new byte[length];
        input.readFully(raw);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException failure) {
            throw new IOException("Projection text is not valid UTF-8", failure);
        }
    }
}
