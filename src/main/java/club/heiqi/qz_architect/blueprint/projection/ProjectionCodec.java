package club.heiqi.qz_architect.blueprint.projection;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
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
     * 存档格式版本：当前<b>唯一</b>被接受的版本。版本字节不等于它即不合法，解码抛
     * {@link UnsupportedProjectionVersionException}，不补算、不迁移。
     *
     * <p><b>与协议版本无关</b>（wire 版本见 {@code BlueprintPlacementProtocol.VERSION}）；本批只收紧接受
     * 集合，不递增版本号。未发布期间协议可以整族推翻，存档同样只有这一套权威定义。</p>
     */
    private static final int VERSION = 2;
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    /** 单段文本（注册名 / UUID / 显示名）的 UTF-8 字节上限。 */
    private static final int MAX_TEXT_BYTES = 4096;
    /**
     * NBT 指纹的字节上限。
     *
     * <p>指纹是 NBT 二进制的 Base64（比原文大约 1/3），因此比普通文本字段长得多——用
     * {@link #MAX_TEXT_BYTES} 会把"带大 TE 的方块"直接判成损坏存档。上界取无符号 short 的满量程：
     * 长度字段本身就是 short，写侧超过它连编码都做不到。</p>
     */
    private static final int MAX_FINGERPRINT_BYTES = 65535;
    /** 材料表（容器 / 清单）的条目数上限（防损坏文件把内存撑爆）。 */
    private static final int MAX_BUFFER_ENTRIES = 8192;

    private ProjectionCodec() {}

    /**
     * @param projection 投影
     * @return 完整存档字节
     * @throws IOException 字段超界
     */
    public static byte[] encode(Projection projection) throws IOException {
        byte[] qzbp = projection.getQzbp();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(qzbp.length + 256);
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
        // 世界范围：写在 qzbp 之前——qzbp 的长度校验用「剩余字节数」，写在它后面会让校验失败。
        // hasBox == 0 表示投影当前算不出世界范围，是当前版本域内的合法状态（蓝图读不回来 / 受理时未算出），
        // 与旧档无关；此时投影照旧落盘，只是世界里没有框。
        PlacementBounds bounds = projection.getBounds();
        output.writeByte(bounds == null ? 0 : 1);
        // 无论范围有没有都写满 6 个 int：布局恒定，解析偏移不随内容变化
        // （世界轴已在 PlacementBounds.at 校验过，尺寸必然落在 int 内——端点差值 + 1）
        output.writeInt(bounds == null ? 0 : bounds.minX());
        output.writeInt(bounds == null ? 0 : bounds.minY());
        output.writeInt(bounds == null ? 0 : bounds.minZ());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeX());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeY());
        output.writeInt(bounds == null ? 0 : (int) bounds.sizeZ());
        output.write(projection.getTransform().toByteArray());
        LayerSpan layer = projection.getLayer();
        if (layer == null) {
            output.writeByte(0);
            output.writeByte(0);
            output.writeInt(0);
            output.writeInt(0);
        } else {
            output.writeByte(1);
            output.writeByte(layer.getAxis());
            output.writeInt(layer.getStart());
            output.writeInt(layer.getEnd());
        }
        output.writeByte(projection.getMode().getCode());
        output.writeByte(projection.isForce() ? 1 : 0);
        output.writeByte(stateCode(projection.getState()));
        output.writeLong(projection.getDone());
        output.writeLong(projection.getTotal());
        output.writeLong(projection.getLastBatchId());
        output.writeLong(projection.getCreatedAtMillis());
        List<MaterialBuffer.Entry> entries = projection.getBuffer().entries();
        writeMaterialCount(output, entries.size(), "container");
        for (MaterialBuffer.Entry entry : entries) {
            writeKey(output, entry.getKey());
            output.writeLong(entry.getAmount());
        }
        // 材料清单（需要多少）与容器一起落盘：它只取决于蓝图与投影参数，是投影的静态属性。
        // 不落盘的话，玩家重登后视图里的需求量会全部回到 0，而容器存量还在（见 MaterialManifest）。
        List<MaterialManifest.Entry> needs = projection.getManifest().entries();
        writeMaterialCount(output, needs.size(), "manifest");
        for (MaterialManifest.Entry need : needs) {
            writeKey(output, need.getKey());
            output.writeLong(need.getNeed());
        }
        output.writeInt(qzbp.length);
        output.write(qzbp);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param data 存档字节
     * @return 投影
     * @throws UnsupportedProjectionVersionException 版本字节不是当前唯一的 {@link #VERSION}
     * @throws IOException 其余格式不符（magic 不匹配 / 截断 / 长度不符 / 非法取值）
     */
    public static Projection decode(byte[] data) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(data));
        if (input.readInt() != MAGIC) {
            throw new IOException("Projection file magic does not match");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            // 特有类型：存储层据此把"版本不符（保留原路径）"与"真损坏（隔离改名）"分开，
            // 不必解析异常消息去猜类别。
            throw new UnsupportedProjectionVersionException(version, VERSION);
        }
        long id = input.readLong();
        String ownerId = readText(input);
        String ownerName = readText(input);
        int dimension = input.readInt();
        int originX = input.readInt();
        int originY = input.readInt();
        int originZ = input.readInt();
        PlacementBounds bounds = null;
        // 世界范围段在当前版本里恒存在，布局恒定：1 字节 hasBox + 6 个 int。旧版本的文件在上一句的版本
        // 判定处就被拒绝了，解码不会走到这里多读或少读任何字节。
        // hasBox == 0 是当前版本域内的合法状态（投影当前算不出世界范围），此时 bounds 保持 null。
        int hasBox = input.readUnsignedByte();
        int boxMinX = input.readInt();
        int boxMinY = input.readInt();
        int boxMinZ = input.readInt();
        int boxSizeX = input.readInt();
        int boxSizeY = input.readInt();
        int boxSizeZ = input.readInt();
        if (hasBox == 1) {
            try {
                bounds = PlacementBounds.at(boxMinX, boxMinY, boxMinZ, boxSizeX, boxSizeY, boxSizeZ);
            } catch (IllegalArgumentException failure) {
                throw new IOException("Projection box is not a valid world box", failure);
            }
        } else if (hasBox != 0) {
            throw new IOException("Projection box flag must be 0 or 1");
        }
        byte[] matrix = new byte[9];
        input.readFully(matrix);
        OrthogonalTransform transform = decodeTransform(matrix);
        LayerSpan layer = null;
        int hasLayer = input.readUnsignedByte();
        int layerAxis = input.readUnsignedByte();
        int layerStart = input.readInt();
        int layerEnd = input.readInt();
        if (hasLayer == 1) {
            layer = new LayerSpan(layerAxis, layerStart, layerEnd);
        } else if (hasLayer != 0) {
            throw new IOException("Projection layer flag must be 0 or 1");
        }
        PlacementMode mode = decodeMode(input.readUnsignedByte());
        int forceCode = input.readUnsignedByte();
        if (forceCode != 0 && forceCode != 1) {
            throw new IOException("Projection force flag must be 0 or 1");
        }
        ProjectionState state = stateOf(input.readUnsignedByte());
        long done = input.readLong();
        long total = input.readLong();
        long lastBatchId = input.readLong();
        long createdAt = input.readLong();
        int bufferCount = readMaterialCount(input, "container");
        List<MaterialBuffer.Entry> entries = new ArrayList<MaterialBuffer.Entry>(bufferCount);
        for (int index = 0; index < bufferCount; index++) {
            MaterialKey key = readKey(input);
            long amount = input.readLong();
            if (amount <= 0L) {
                throw new IOException("Projection material amount must be positive: " + amount);
            }
            entries.add(new MaterialBuffer.Entry(key, amount));
        }
        // 材料清单段同样恒存在：当前版本的写侧无条件写它，读侧也无条件读它。
        int manifestCount = readMaterialCount(input, "manifest");
        List<MaterialManifest.Entry> needs = new ArrayList<MaterialManifest.Entry>(manifestCount);
        for (int index = 0; index < manifestCount; index++) {
            MaterialKey key = readKey(input);
            long need = input.readLong();
            if (need <= 0L) {
                throw new IOException("Projection material need must be positive: " + need);
            }
            needs.add(new MaterialManifest.Entry(key, need));
        }
        int qzbpLength = input.readInt();
        if (qzbpLength <= 0 || qzbpLength != input.available()) {
            throw new IOException("Projection blueprint byte length does not match the file");
        }
        byte[] qzbp = new byte[qzbpLength];
        input.readFully(qzbp);
        Projection projection = new Projection(
            id, ownerId, ownerName, dimension, originX, originY, originZ,
            transform, layer, mode, forceCode == 1, qzbp, createdAt);
        projection.setBounds(bounds);
        projection.setState(state);
        projection.setProgress(done, total);
        projection.setLastBatchId(lastBatchId);
        MaterialBuffer buffer = projection.getBuffer();
        for (MaterialBuffer.Entry entry : entries) {
            buffer.deposit(entry.getKey(), entry.getAmount());
        }
        MaterialManifest manifest = projection.getManifest();
        for (MaterialManifest.Entry need : needs) {
            manifest.record(need.getKey(), need.getNeed());
        }
        return projection;
    }

    /**
     * 状态 → 存档码。<b>显式映射</b>：持久化契约不由枚举声明顺序决定（与线上码表同一条理由）。
     *
     * @param state 状态
     * @return 存档码
     */
    public static int stateCode(ProjectionState state) {
        switch (state) {
            case MARKED:
                return 0;
            case BUILDING:
                return 1;
            case COMPLETE:
                return 2;
            case REMOVING:
                return 3;
            case MOVING:
                return 4;
            default:
                throw new IllegalArgumentException("Unmapped projection state: " + state);
        }
    }

    /**
     * @param code 存档码
     * @return 状态
     * @throws IOException 未知码
     */
    public static ProjectionState stateOf(int code) throws IOException {
        switch (code) {
            case 0:
                return ProjectionState.MARKED;
            case 1:
                return ProjectionState.BUILDING;
            case 2:
                return ProjectionState.COMPLETE;
            case 3:
                return ProjectionState.REMOVING;
            case 4:
                return ProjectionState.MOVING;
            default:
                throw new IOException("Unknown projection state code: " + code);
        }
    }

    /** 变换矩阵里的非法取值是<b>数据</b>问题（文件损坏），必须变成 IOException 交给隔离链。 */
    private static OrthogonalTransform decodeTransform(byte[] matrix) throws IOException {
        try {
            return OrthogonalTransform.decode(matrix);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Projection transform matrix is not orthonormal", failure);
        }
    }

    /** 同上：模式码来自文件，未知码是数据问题。 */
    private static PlacementMode decodeMode(int code) throws IOException {
        try {
            return PlacementMode.fromCode(code);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Unknown projection placement mode: " + code, failure);
        }
    }

    /** 写一张材料表的条目数（带上限校验）。 */
    private static void writeMaterialCount(DataOutputStream output, int count, String what) throws IOException {
        if (count > MAX_BUFFER_ENTRIES) {
            throw new IOException("Projection " + what + " entry count is too large: " + count);
        }
        output.writeInt(count);
    }

    /** 读一张材料表的条目数（带上限校验）。 */
    private static int readMaterialCount(DataInputStream input, String what) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_BUFFER_ENTRIES) {
            throw new IOException("Projection " + what + " entry count is out of range: " + count);
        }
        return count;
    }

    /** 写一条物品身份（注册名 + 损害值 + 可选 NBT 指纹）。 */
    private static void writeKey(DataOutputStream output, MaterialKey key) throws IOException {
        writeText(output, key.getName());
        output.writeInt(key.getDamage());
        String fingerprint = key.getNbtFingerprint();
        if (fingerprint == null) {
            // 只写标志位：多写一个占位 short 会让解码侧少跳 2 字节，后续字段全部错位
            // （往返用例实测：容器数量被读成 0，触发"数量必须为正"）
            output.writeByte(0);
            return;
        }
        byte[] raw = fingerprint.getBytes(UTF_8);
        if (raw.length > MAX_FINGERPRINT_BYTES) {
            throw new IOException("Projection material NBT fingerprint is too long: " + raw.length);
        }
        output.writeByte(1);
        output.writeShort(raw.length);
        output.write(raw);
    }

    /** 读一条物品身份。指纹标志位与 layer / force 同口径：取值非法即按数据损坏拒绝。 */
    private static MaterialKey readKey(DataInputStream input) throws IOException {
        String name = readText(input);
        int damage = input.readInt();
        int flag = input.readUnsignedByte();
        if (flag != 0 && flag != 1) {
            throw new IOException("Projection material NBT flag must be 0 or 1");
        }
        String fingerprint = flag == 1 ? readFingerprint(input) : null;
        return new MaterialKey(name, damage, fingerprint);
    }

    private static void writeText(DataOutputStream output, String text) throws IOException {
        byte[] raw = text.getBytes(UTF_8);
        if (raw.length > MAX_TEXT_BYTES) {
            throw new IOException("Projection text field is too long: " + raw.length);
        }
        output.writeShort(raw.length);
        output.write(raw);
    }

    private static String readText(DataInputStream input) throws IOException {
        int length = input.readUnsignedShort();
        if (length > MAX_TEXT_BYTES) {
            throw new IOException("Projection text field is too long: " + length);
        }
        byte[] raw = new byte[length];
        input.readFully(raw);
        return new String(raw, UTF_8);
    }

    /** 读指纹：长度字段是 unsigned short，本身已封顶 {@link #MAX_FINGERPRINT_BYTES}，无需再判。 */
    private static String readFingerprint(DataInputStream input) throws IOException {
        int length = input.readUnsignedShort();
        byte[] raw = new byte[length];
        input.readFully(raw);
        return new String(raw, UTF_8);
    }
}
