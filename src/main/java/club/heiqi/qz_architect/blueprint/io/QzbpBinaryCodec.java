package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

/** QZBP v3 的确定性对象与流式编解码器；所有读取路径共享同一 header/cell 语义。 */
public final class QzbpBinaryCodec {

    private static final byte[] MAGIC = { 'Q', 'Z', 'B', 'P' };
    /**
     * 当前格式版本。
     *
     * <p><b>v3 变更</b>：header 增加放置原点 {@code originX/Y/Z}，并在同一 header 中保存
     * {@link SourceManifest}；捕获 cell 还保留 {@code UNOBSERVED}、{@code IGNORED} 和未知载荷的原始语义。
     * 原点使用 {@link VarInts#readVarUInt63} / {@link VarInts#writeVarUInt63} 的无符号 LEB128 承载，
     * 值取「局部坐标 + 1」以避开 0，解码端减 1 后由 {@link BlueprintHeader} 校验。
     * 实验阶段不提供 v1/v2 解码入口；旧件读到其它版本时明确拒绝，避免静默解释分叉。</p>
     */
    private static final long FORMAT_VERSION = 3;

    private QzbpBinaryCodec() {}

    public interface CubicCellSource {

        CubicCell get(long cellIndex) throws IOException;
    }

    public interface CubicCellSink {

        void begin(BlueprintHeader header, long cellCount) throws IOException;

        void accept(long cellIndex, CubicCell cell) throws IOException;

        void complete() throws IOException;
    }

    static void writeLatest(BlueprintHeader header, CubicCellSource source, OutputStream output) throws IOException {
        writeLatest(header, source, output, BlueprintDecodePolicy.defaultPolicy());
    }

    static void writeLatest(
        BlueprintHeader header,
        CubicCellSource source,
        OutputStream output, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(output, "output");

        writeHeader(output, header, policy);
        for (long cellIndex = 0; cellIndex < header.getCellCount(); cellIndex++) {
            CubicCell cell = source.get(cellIndex);
            if (cell == null) {
                throw new BlueprintFormatException("Cell source returned null at index " + cellIndex);
            }
            validatePadding(header, cellIndex, cell);
            writeCell(output, cell, policy);
        }
    }

    private static void writeHeader(OutputStream output, BlueprintHeader header, BlueprintDecodePolicy policy)
        throws IOException {
        output.write(MAGIC);
        VarInts.writeVarUInt63(output, FORMAT_VERSION);
        writeString(output, header.getId().toString());
        writeString(output, header.getName());
        VarInts.writeVarUInt63(output, header.getSizeX());
        VarInts.writeVarUInt63(output, header.getSizeY());
        VarInts.writeVarUInt63(output, header.getSizeZ());
        // 放置原点（局部坐标）：锚点必须落在蓝图 AABB 内，故用"减一"编码成非负量
        VarInts.writeVarUInt63(output, header.getOriginX() + 1L);
        VarInts.writeVarUInt63(output, header.getOriginY() + 1L);
        VarInts.writeVarUInt63(output, header.getOriginZ() + 1L);
        writeSourceManifest(output, header.getSource(), policy);
    }

    public static void writeLatestHeader(BlueprintHeader header, OutputStream output,
        BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(policy, "policy");
        writeHeader(output, header, policy);
    }

    public static void writeLatestCell(BlueprintHeader header, long cellIndex, CubicCell cell, OutputStream output)
        throws IOException {
        writeLatestCell(header, cellIndex, cell, output, BlueprintDecodePolicy.defaultPolicy());
    }

    public static void writeLatestCell(BlueprintHeader header, long cellIndex, CubicCell cell, OutputStream output,
        BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(output, "output");
        if (cellIndex < 0 || cellIndex >= header.getCellCount()) {
            throw new BlueprintFormatException("Cell index is outside the blueprint header");
        }
        validatePadding(header, cellIndex, cell);
        writeCell(output, cell, policy);
    }

    static Blueprint readLatest(InputStream input, BlueprintDecodePolicy policy) throws IOException {
        MaterializingSink sink = new MaterializingSink();
        readLatestTo(input, policy, sink);
        return sink.getBlueprint();
    }

    static BlueprintHeader readLatestTo(InputStream input, BlueprintDecodePolicy policy, CubicCellSink sink)
        throws IOException {
        return readToVersion(input, policy, sink);
    }

    static BlueprintHeader readLatestHeader(InputStream input, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(policy, "policy");
        return readHeader(input, new DecodeContext(policy));
    }

    private static BlueprintHeader readHeader(InputStream input, DecodeContext context) throws IOException {
        for (int index = 0; index < MAGIC.length; index++) {
            int actual = readRequired(input, "QZBP magic");
            if (actual != (MAGIC[index] & 0xFF)) {
                throw new BlueprintFormatException("Invalid QZBP magic");
            }
        }
        long version = VarInts.readVarUInt63(input);
        if (version != FORMAT_VERSION) {
            throw new BlueprintFormatException("Unsupported QZBP format version: " + version);
        }

        ContentId id = parseContentId(readString(input, context), "blueprint ContentId");
        String name = readString(input, context);
        long sizeX = readPositiveDimension(input, context, "sizeX");
        long sizeY = readPositiveDimension(input, context, "sizeY");
        long sizeZ = readPositiveDimension(input, context, "sizeZ");
        long originX = readOrigin(input, "originX");
        long originY = readOrigin(input, "originY");
        long originZ = readOrigin(input, "originZ");
        SourceManifest source = readSourceManifest(input, context);

        try {
            return new BlueprintHeader(id, name, sizeX, sizeY, sizeZ, originX, originY, originZ, source);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid QZBP blueprint header", exception);
        }
    }

    private static BlueprintHeader readToVersion(
        InputStream input,
        BlueprintDecodePolicy policy,
        CubicCellSink sink) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(sink, "sink");
        CellReader reader = new CellReader(input, policy);
        BlueprintHeader header = reader.getHeader();
        sink.begin(header, header.getCellCount());
        for (long cellIndex = 0; cellIndex < header.getCellCount(); cellIndex++) {
            sink.accept(cellIndex, reader.readNext());
        }
        sink.complete();
        return header;
    }

    /**
     * 唯一 cell 布局：状态调色板/稠密 ID，随后按位置递增的稀疏组件集合。
     * 集合内按组件 ID 递增编码 ID、schema ID/version、来源描述可选标志/字符串、载荷长度/字节。
     * 状态 schema 仍只由调色板保存，不另存第二份完整内容或 TE 表。
     *
     * <p>复制载荷前执行与解码相同的单载荷、每位置组件数及整个 cell 载荷总量预算。
     * NBT 的语义、解码深度及坐标盖写仍由可信宿主适配器负责。</p>
     */
    private static void writeCell(OutputStream output, CubicCell cell, BlueprintDecodePolicy policy) throws IOException {
        // 输出任何 cell 字节及复制 payload 之前检查同一组集合限额；不信任来源已经检查过。
        long componentBytes = 0L;
        for (int entry = 0; entry < cell.getComponentPositionCount(); entry++) {
            int count = cell.getComponentCountByEntry(entry);
            policy.requireComponentCount(count);
            for (int component = 0; component < count; component++) {
                int size = cell.getComponentByEntry(entry, component).size();
                if (size > policy.getMaxTileEntityPayloadBytes()) {
                    throw new BlueprintTooLargeException("Component payload byte length exceeds encode policy");
                }
                componentBytes = policy.consumeCellComponentPayloadBytes(componentBytes, size);
            }
        }
        VarInts.writeVarUInt63(output, cell.getPaletteCount());
        for (int paletteId = 1; paletteId < cell.getPaletteCount(); paletteId++) {
            writeState(output, cell.getPaletteState(paletteId));
        }
        for (int localIndex = 0; localIndex < CubicCell.VOLUME; localIndex++) {
            VarInts.writeVarUInt63(output, cell.getPaletteId(localIndex));
        }
        VarInts.writeVarUInt63(output, cell.getComponentPositionCount());
        for (int entry = 0; entry < cell.getComponentPositionCount(); entry++) {
            VarInts.writeVarUInt63(output, cell.getComponentLocalIndex(entry));
            int count = cell.getComponentCountByEntry(entry);
            VarInts.writeVarUInt63(output, count);
            for (int component = 0; component < count; component++) {
                ComponentData data = cell.getComponentByEntry(entry, component);
                writeString(output, data.getId().toString());
                writeString(output, data.getSchema().getFormatId().toString());
                VarInts.writeVarUInt63(output, data.getSchema().getVersion());
                output.write(data.getSourceFormat() == null ? 0 : 1);
                if (data.getSourceFormat() != null) writeString(output, data.getSourceFormat());
                VarInts.writeVarUInt63(output, data.size());
                output.write(data.getPayload());
            }
        }
        VarInts.writeVarUInt63(output, cell.getCapturePositionCount());
        // 捕获记录与 TE 组件共享同一份 cell 级载荷预算，与解码侧的单一累加器同源：
        // 否则写侧每份捕获内容各自重置，解出同一份文件会因累计超限而失败。
        long[] nestedComponentBytes = new long[] { componentBytes };
        for (int entry = 0; entry < cell.getCapturePositionCount(); entry++) {
            CaptureCell capture = cell.getCaptureByEntry(entry);
            VarInts.writeVarUInt63(output, capture.localIndex());
            writeCaptureCell(output, capture, policy, nestedComponentBytes);
        }
    }

    private static void writeCaptureCell(OutputStream output, CaptureCell capture, BlueprintDecodePolicy policy,
        long[] componentBytes) throws IOException {
        switch (capture.kind()) {
            case UNOBSERVED:
                output.write(1);
                writeString(output, capture.cause());
                return;
            case IGNORED:
                output.write(2);
                writeCaptureIgnoreReason(output, capture.reason(), policy, 0, componentBytes);
                return;
            case OBSERVED:
                output.write(3);
                writeBlueprintContent(output, capture.content(), policy, 0, componentBytes);
                return;
            default:
                throw new AssertionError(capture.kind());
        }
    }

    private static void writeCaptureIgnoreReason(OutputStream output, CaptureIgnoreReason reason,
        BlueprintDecodePolicy policy, int depth, long[] componentBytes) throws IOException {
        if (depth > 8) throw new BlueprintFormatException("Capture reason nesting exceeds the wire limit");
        VarInts.writeVarUInt63(output, reasonKindCode(reason.kind()));
        writeString(output, reason.cause());
        BlueprintContent original = reason.originalContent();
        output.write(original == null ? 0 : 1);
        if (original != null) writeBlueprintContent(output, original, policy, depth + 1, componentBytes);
    }

    private static void writeBlueprintContent(OutputStream output, BlueprintContent content,
        BlueprintDecodePolicy policy, int depth, long[] componentBytes) throws IOException {
        if (depth > 8) throw new BlueprintFormatException("Capture content nesting exceeds the wire limit");
        int kind = content.getKind() == BlueprintContent.Kind.EMPTY ? 1
            : content.getKind() == BlueprintContent.Kind.CONTENT ? 2 : 3;
        output.write(kind);
        writeSourceManifest(output, content.getSource(), policy);
        writeCompleteness(output, content.getCompleteness());
        if (content.getKind() == BlueprintContent.Kind.UNKNOWN) {
            writeCaptureIgnoreReason(output, content.getReason(), policy, depth + 1, componentBytes);
            return;
        }
        if (content.getKind() == BlueprintContent.Kind.CONTENT) {
            writeState(output, content.getState());
        }
        ComponentData[] values = content.getComponents();
        policy.requireComponentCount(values.length);
        VarInts.writeVarUInt63(output, values.length);
        for (ComponentData value : values) {
            if (value.size() > policy.getMaxTileEntityPayloadBytes()) {
                throw new BlueprintTooLargeException("Nested component payload byte length exceeds encode policy");
            }
            componentBytes[0] = policy.consumeCellComponentPayloadBytes(componentBytes[0], value.size());
            writeComponent(output, value);
        }
    }

    private static void writeCompleteness(OutputStream output, CaptureCompleteness completeness) throws IOException {
        VarInts.writeVarUInt63(output, completeness.getTotal());
        VarInts.writeVarUInt63(output, completeness.getObserved());
        VarInts.writeVarUInt63(output, completeness.getUnobserved());
        VarInts.writeVarUInt63(output, completeness.getIgnored());
    }

    private static void writeComponent(OutputStream output, ComponentData data) throws IOException {
        writeString(output, data.getId().toString());
        writeString(output, data.getSchema().getFormatId().toString());
        VarInts.writeVarUInt63(output, data.getSchema().getVersion());
        output.write(data.getSourceFormat() == null ? 0 : 1);
        if (data.getSourceFormat() != null) writeString(output, data.getSourceFormat());
        VarInts.writeVarUInt63(output, data.size());
        output.write(data.getPayload());
    }

    private static long reasonKindCode(CaptureIgnoreReason.Kind kind) {
        switch (kind) {
            case UNKNOWN_SCHEMA: return 1L;
            case UNDETERMINED_FLUID: return 2L;
            case UNSUPPORTED: return 3L;
            case READ_FAILURE: return 4L;
            default: throw new AssertionError(kind);
        }
    }

    /**
     * 唯一现行状态体布局：schema 格式 ID 字符串、非负 int 范围的 VarUInt63 语义版本、
     * 内容 ID 字符串、属性数及按键严格递增的属性。空态只有隐式调色板槽位 0，没有状态体。
     * 完整、流式与索引路径共用此布局；schema 字符串和其他字符串共用解码预算。
     */
    private static void writeState(OutputStream output, BlueprintState state) throws IOException {
        if (state == null || state.isEmpty()) {
            throw new BlueprintFormatException("Only content states may have a QZBP state body");
        }
        writeString(output, state.getSchema().getFormatId().toString());
        VarInts.writeVarUInt63(output, state.getSchema().getVersion());
        writeString(output, state.getType().toString());
        VarInts.writeVarUInt63(output, state.getPropertyCount());
        ContentId previous = null;
        for (int propertyIndex = 0; propertyIndex < state.getPropertyCount(); propertyIndex++) {
            ContentId key = state.getPropertyKey(propertyIndex);
            if (previous != null && previous.compareTo(key) >= 0) {
                throw new BlueprintFormatException("State properties are not in canonical key order");
            }
            writeString(output, key.toString());
            writeValue(output, state.getPropertyValue(propertyIndex));
            previous = key;
        }
    }

    private static void writeValue(OutputStream output, StateValue value) throws IOException {
        Objects.requireNonNull(value, "value");
        switch (value.getKind()) {
            case DIRECTION:
                output.write(1);
                output.write(value.getDirection().getCode());
                return;
            case AXIS:
                output.write(2);
                output.write(value.getAxis().getCode());
                return;
            case DIRECTION_SET:
                output.write(3);
                output.write(value.getDirectionMask());
                return;
            case DISCRETE_YAW:
                output.write(4);
                VarInts.writeVarUInt63(output, value.getDiscreteYawStepCount());
                VarInts.writeVarUInt63(output, value.getDiscreteYawIndex());
                return;
            case BOOLEAN:
                output.write(5);
                output.write(value.getBoolean() ? 1 : 0);
                return;
            case INTEGER:
                output.write(6);
                VarInts.writeZigZag32(output, value.getInteger());
                return;
            case TOKEN:
                output.write(7);
                writeString(output, value.getToken());
                return;
            default:
                throw new AssertionError(value.getKind());
        }
    }

    private static CubicCell readCell(InputStream input, DecodeContext context) throws IOException {
        long paletteCountValue = VarInts.readVarUInt63(input);
        if (paletteCountValue < 1 || paletteCountValue > PaletteIdVolume.MAX_PALETTE_COUNT) {
            throw new BlueprintFormatException("CubicCell palette count is outside 1..4097");
        }
        int paletteCount = (int) paletteCountValue;
        context.consumeStates(paletteCount - 1L);

        BlueprintState[] palette = new BlueprintState[paletteCount];
        palette[0] = BlueprintState.empty();
        Set<BlueprintState> uniqueStates = new HashSet<BlueprintState>();
        for (int paletteId = 1; paletteId < paletteCount; paletteId++) {
            BlueprintState state = readState(input, context);
            if (!uniqueStates.add(state)) {
                throw new BlueprintFormatException("CubicCell palette contains a duplicate content state");
            }
            palette[paletteId] = state;
        }

        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, paletteCount);
        int[] decodedIds = new int[CubicCell.VOLUME];
        boolean[] referenced = new boolean[paletteCount];
        int nextFirstReference = 1;
        for (int localIndex = 0; localIndex < CubicCell.VOLUME; localIndex++) {
            long idValue = VarInts.readVarUInt63(input);
            if (idValue >= paletteCount) {
                throw new BlueprintFormatException("Local palette ID is outside the CubicCell palette");
            }
            int id = (int) idValue;
            if (id != 0 && !referenced[id]) {
                if (id != nextFirstReference) {
                    throw new BlueprintFormatException("Local palette IDs do not follow first-reference order");
                }
                referenced[id] = true;
                nextFirstReference++;
            }
            ids.append(id);
            decodedIds[localIndex] = id;
        }
        if (nextFirstReference != paletteCount) {
            throw new BlueprintFormatException("CubicCell palette contains an unreferenced content state");
        }

        long countValue = VarInts.readVarUInt63(input);
        if (countValue > CubicCell.VOLUME) {
            throw new BlueprintFormatException("CubicCell TileEntity count exceeds its slot count");
        }
        int count = (int) countValue;
        int[] tileEntityIndices = new int[count];
        ComponentData[][] components = new ComponentData[count][];
        long componentBytes = 0L;
        int previousIndex = -1;
        for (int entry = 0; entry < count; entry++) {
            long localIndexValue = VarInts.readVarUInt63(input);
            if (localIndexValue >= CubicCell.VOLUME || localIndexValue <= previousIndex) {
                throw new BlueprintFormatException("TileEntity local indices are not strictly increasing");
            }
            int localIndex = (int) localIndexValue;
            if (decodedIds[localIndex] == 0) {
                throw new BlueprintFormatException("EmptyState cannot carry TileEntity data");
            }
            long componentCount = VarInts.readVarUInt63(input);
            context.policy.requireComponentCount(componentCount);
            // 不按未受信任的数量预分配；逐项身份/格式/来源串共用累计字符串预算，字节受载荷限额约束。
            if (componentCount < 1 || componentCount > Integer.MAX_VALUE) {
                throw new BlueprintFormatException("Invalid component count");
            }
            java.util.List<ComponentData> decodedComponents = new java.util.ArrayList<ComponentData>();
            ContentId previousComponent = null;
            for (int component = 0; component < componentCount; component++) {
                ContentId id = parseContentId(readString(input, context), "component ContentId");
                if (previousComponent != null && previousComponent.compareTo(id) >= 0) {
                    throw new BlueprintFormatException("Component IDs must be strictly increasing");
                }
                ContentId format = parseContentId(readString(input, context), "component schema ContentId");
                long version = VarInts.readVarUInt63(input);
                if (version > Integer.MAX_VALUE) throw new BlueprintFormatException("Component schema version overflow");
                int hasSource = input.read();
                if (hasSource != 0 && hasSource != 1) throw new BlueprintFormatException("Invalid source format flag");
                String source = hasSource == 1 ? readString(input, context) : null;
                long payloadLength = VarInts.readVarUInt63(input);
                if (payloadLength > Integer.MAX_VALUE) throw new BlueprintFormatException("Component payload overflow");
                context.requireTileEntityPayloadBytes(payloadLength);
                componentBytes = context.policy.consumeCellComponentPayloadBytes(componentBytes, payloadLength);
                decodedComponents.add(new ComponentData(id, new SchemaRef(format, (int) version), source,
                    readBytes(input, (int) payloadLength, "component payload")));
                previousComponent = id;
            }
            components[entry] = decodedComponents.toArray(new ComponentData[decodedComponents.size()]);
            tileEntityIndices[entry] = localIndex;
            previousIndex = localIndex;
        }

        long captureCountValue = VarInts.readVarUInt63(input);
        if (captureCountValue > CubicCell.VOLUME) {
            throw new BlueprintFormatException("CubicCell capture record count exceeds its slot count");
        }
        int captureCount = (int) captureCountValue;
        CaptureCell[] captureCells = new CaptureCell[captureCount];
        long previousCaptureIndex = -1L;
        long[] nestedComponentBytes = new long[] { componentBytes };
        for (int entry = 0; entry < captureCount; entry++) {
            long localIndex = VarInts.readVarUInt63(input);
            if (localIndex >= CubicCell.VOLUME || localIndex <= previousCaptureIndex) {
                throw new BlueprintFormatException("Capture local indices are not strictly increasing");
            }
            int kind = readRequired(input, "capture cell kind");
            try {
                if (kind == 1) {
                    captureCells[entry] = CaptureCell.unobserved(localIndex, readString(input, context));
                } else if (kind == 2) {
                    captureCells[entry] = CaptureCell.ignored(localIndex,
                        readCaptureIgnoreReason(input, context, nestedComponentBytes, 0));
                } else if (kind == 3) {
                    captureCells[entry] = CaptureCell.observed(localIndex,
                        readBlueprintContent(input, context, nestedComponentBytes, 0));
                } else {
                    throw new BlueprintFormatException("Unknown capture cell kind: " + kind);
                }
            } catch (IllegalArgumentException exception) {
                throw new BlueprintFormatException("Invalid capture cell", exception);
            }
            previousCaptureIndex = localIndex;
        }

        try {
            return new CubicCell(palette, ids.freeze(), tileEntityIndices, components, captureCells);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid canonical CubicCell", exception);
        }
    }

    private static CaptureIgnoreReason readCaptureIgnoreReason(InputStream input, DecodeContext context,
        long[] componentBytes, int depth) throws IOException {
        if (depth > 8) throw new BlueprintFormatException("Capture reason nesting exceeds the wire limit");
        CaptureIgnoreReason.Kind kind = reasonKind(VarInts.readVarUInt63(input));
        String cause = readString(input, context);
        int hasOriginal = readRequired(input, "capture original content flag");
        if (hasOriginal != 0 && hasOriginal != 1) {
            throw new BlueprintFormatException("Capture original content flag must be zero or one");
        }
        BlueprintContent original = hasOriginal == 1
            ? readBlueprintContent(input, context, componentBytes, depth + 1) : null;
        try {
            switch (kind) {
                case UNKNOWN_SCHEMA: return CaptureIgnoreReason.unknownSchema(original, cause);
                case UNDETERMINED_FLUID: return CaptureIgnoreReason.undeterminedFluid(original, cause);
                case UNSUPPORTED: return CaptureIgnoreReason.unsupported(original, cause);
                case READ_FAILURE:
                    if (original != null) throw new BlueprintFormatException("READ_FAILURE cannot carry original content");
                    return CaptureIgnoreReason.readFailure(cause);
                default: throw new AssertionError(kind);
            }
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid capture ignore reason", exception);
        }
    }

    private static CaptureIgnoreReason.Kind reasonKind(long code) throws BlueprintFormatException {
        if (code < 1L || code > 4L) {
            throw new BlueprintFormatException("Unknown capture ignore reason: " + code);
        }
        switch ((int) code) {
            case 1: return CaptureIgnoreReason.Kind.UNKNOWN_SCHEMA;
            case 2: return CaptureIgnoreReason.Kind.UNDETERMINED_FLUID;
            case 3: return CaptureIgnoreReason.Kind.UNSUPPORTED;
            case 4: return CaptureIgnoreReason.Kind.READ_FAILURE;
            default: throw new BlueprintFormatException("Unknown capture ignore reason: " + code);
        }
    }

    private static BlueprintContent readBlueprintContent(InputStream input, DecodeContext context,
        long[] componentBytes, int depth) throws IOException {
        if (depth > 8) throw new BlueprintFormatException("Capture content nesting exceeds the wire limit");
        int kind = readRequired(input, "blueprint content kind");
        SourceManifest source = readSourceManifest(input, context);
        long total = VarInts.readVarUInt63(input);
        long observed = VarInts.readVarUInt63(input);
        long unobserved = VarInts.readVarUInt63(input);
        long ignored = VarInts.readVarUInt63(input);
        CaptureCompleteness completeness;
        try {
            completeness = CaptureCompleteness.partial(total, observed, unobserved, ignored);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid capture completeness", exception);
        }
        try {
            if (kind == 3) {
                CaptureIgnoreReason reason = readCaptureIgnoreReason(input, context, componentBytes, depth + 1);
                return BlueprintContent.unknown(source, reason, completeness);
            }
            if (kind != 1 && kind != 2) throw new BlueprintFormatException("Unknown blueprint content kind: " + kind);
            BlueprintState state = kind == 1 ? BlueprintState.empty() : readState(input, context);
            long componentCountValue = VarInts.readVarUInt63(input);
            context.policy.requireComponentCount(componentCountValue);
            if (componentCountValue > Integer.MAX_VALUE) throw new BlueprintFormatException("Content component count overflow");
            int componentCount = (int) componentCountValue;
            Map<ContentId, ComponentData> values = new LinkedHashMap<ContentId, ComponentData>();
            ContentId previous = null;
            for (int index = 0; index < componentCount; index++) {
                ComponentData component = readComponent(input, context, componentBytes);
                if (previous != null && previous.compareTo(component.getId()) >= 0) {
                    throw new BlueprintFormatException("Content component IDs must be strictly increasing");
                }
                if (values.put(component.getId(), component) != null) {
                    throw new BlueprintFormatException("Content contains duplicate component identity");
                }
                previous = component.getId();
            }
            return BlueprintContent.state(state, values, source, completeness);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid blueprint content", exception);
        }
    }

    private static ComponentData readComponent(InputStream input, DecodeContext context, long[] componentBytes)
        throws IOException {
        ContentId id = parseContentId(readString(input, context), "nested component ContentId");
        ContentId format = parseContentId(readString(input, context), "nested component schema ContentId");
        long version = VarInts.readVarUInt63(input);
        if (version > Integer.MAX_VALUE) throw new BlueprintFormatException("Nested component schema version overflow");
        int hasSource = readRequired(input, "nested component source format flag");
        if (hasSource != 0 && hasSource != 1) throw new BlueprintFormatException("Invalid nested component source format flag");
        String source = hasSource == 1 ? readString(input, context) : null;
        long payloadLength = VarInts.readVarUInt63(input);
        if (payloadLength > Integer.MAX_VALUE) throw new BlueprintFormatException("Nested component payload overflow");
        context.requireTileEntityPayloadBytes(payloadLength);
        componentBytes[0] = context.policy.consumeCellComponentPayloadBytes(componentBytes[0], payloadLength);
        return new ComponentData(id, new SchemaRef(format, (int) version), source,
            readBytes(input, (int) payloadLength, "nested component payload"));
    }

    private static BlueprintState readState(InputStream input, DecodeContext context) throws IOException {
        ContentId formatId = parseContentId(readString(input, context), "state schema ContentId");
        long schemaVersion = VarInts.readVarUInt63(input);
        // 缩窄到模型版本之前校验，避免溢出值伪装为合法版本。
        if (schemaVersion > Integer.MAX_VALUE) {
            throw new BlueprintFormatException("State schema version exceeds non-negative integer range");
        }
        SchemaRef schema = new SchemaRef(formatId, (int) schemaVersion);
        ContentId type = parseContentId(readString(input, context), "state ContentId");
        long propertyCountValue = VarInts.readVarUInt63(input);
        context.consumeProperties(propertyCountValue);
        if (propertyCountValue > Integer.MAX_VALUE) {
            throw new BlueprintFormatException("State property count exceeds Java array capacity");
        }
        int propertyCount = (int) propertyCountValue;
        ContentId[] keys = new ContentId[propertyCount];
        StateValue[] values = new StateValue[propertyCount];
        ContentId previous = null;
        for (int propertyIndex = 0; propertyIndex < propertyCount; propertyIndex++) {
            ContentId key = parseContentId(readString(input, context), "property ContentId");
            if (previous != null && previous.compareTo(key) >= 0) {
                throw new BlueprintFormatException("State property keys are not strictly increasing");
            }
            keys[propertyIndex] = key;
            values[propertyIndex] = readValue(input, context);
            previous = key;
        }
        try {
            return BlueprintState.content(schema, type, keys, values);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid content state", exception);
        }
    }

    private static StateValue readValue(InputStream input, DecodeContext context) throws IOException {
        int tag = readRequired(input, "state value tag");
        try {
            switch (tag) {
                case 1:
                    return StateValue.direction(StateValue.Direction.fromCode(readRequired(input, "direction code")));
                case 2:
                    return StateValue.axis(StateValue.Axis.fromCode(readRequired(input, "axis code")));
                case 3:
                    int mask = readRequired(input, "direction mask");
                    if ((mask & 0xC0) != 0) {
                        throw new BlueprintFormatException("Direction set uses reserved mask bits");
                    }
                    return StateValue.directionSet(mask);
                case 4:
                    long stepCount = VarInts.readVarUInt63(input);
                    context.requireYawSteps(stepCount);
                    if (stepCount <= 0 || stepCount % 4 != 0) {
                        throw new BlueprintFormatException("Discrete yaw step count is not positive and divisible by four");
                    }
                    long index = VarInts.readVarUInt63(input);
                    if (index >= stepCount) {
                        throw new BlueprintFormatException("Discrete yaw index is outside the step count");
                    }
                    return StateValue.discreteYaw(stepCount, index);
                case 5:
                    int booleanCode = readRequired(input, "boolean code");
                    if (booleanCode != 0 && booleanCode != 1) {
                        throw new BlueprintFormatException("Boolean code must be zero or one");
                    }
                    return StateValue.booleanValue(booleanCode == 1);
                case 6:
                    return StateValue.integer(VarInts.readZigZag32(input));
                case 7:
                    return StateValue.token(readString(input, context));
                default:
                    throw new BlueprintFormatException("Unknown state value tag: " + tag);
            }
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid state value payload", exception);
        }
    }

    /** 写侧与解码侧同点的清单限额：超限必须在本地报错，而不是产出上传后才被拒绝的文件。 */
    private static void requireManifestEntries(BlueprintDecodePolicy policy, long count, String what)
        throws BlueprintTooLargeException {
        if (count > policy.getMaxManifestEntries()) {
            throw new BlueprintTooLargeException(what + " exceeds encode policy");
        }
    }

    private static void writeSourceManifest(OutputStream output, SourceManifest source,
        BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(source, "source");
        VarInts.writeVarUInt63(output, sourceOriginCode(source.getOrigin()));
        EnvironmentManifest environment = source.getEnvironment();
        output.write(environment.isKnown() ? 1 : 0);
        if (environment.isKnown()) {
            writeString(output, environment.getMinecraftVersion());
            writeString(output, environment.getLoader());
            writeString(output, environment.getLoaderVersion());
            Map<String, String> mods = new TreeMap<String, String>(environment.getModVersions());
            // 写侧执行与解码侧同点的清单限额：超限在本地报错，而不是上传后才被服务端拒绝。
            requireManifestEntries(policy, mods.size(), "environment mod count");
            VarInts.writeVarUInt63(output, mods.size());
            for (Map.Entry<String, String> entry : mods.entrySet()) {
                writeString(output, entry.getKey());
                writeString(output, entry.getValue());
            }
        }
        List<SourceManifest.AdapterUse> uses = source.getUses();
        requireManifestEntries(policy, uses.size(), "adapter use count");
        VarInts.writeVarUInt63(output, uses.size());
        for (SourceManifest.AdapterUse use : uses) {
            writeString(output, use.getAdapterId().toString());
            writeString(output, use.getContractVersion());
            List<SchemaRef> schemas = use.getSchemas();
            requireManifestEntries(policy, schemas.size(), "adapter schema count");
            VarInts.writeVarUInt63(output, schemas.size());
            for (SchemaRef schema : schemas) {
                writeString(output, schema.getFormatId().toString());
                VarInts.writeVarUInt63(output, schema.getVersion());
            }
        }
        VarInts.writeVarUInt63(output, source.getCaptureGeneration());
    }

    private static SourceManifest readSourceManifest(InputStream input, DecodeContext context) throws IOException {
        long originCode = VarInts.readVarUInt63(input);
        SourceManifest.CaptureOrigin origin = sourceOrigin(originCode);
        int knownCode = readRequired(input, "environment known flag");
        if (knownCode != 0 && knownCode != 1) {
            throw new BlueprintFormatException("Environment known flag must be zero or one");
        }
        EnvironmentManifest environment;
        if (knownCode == 0) {
            environment = EnvironmentManifest.unknown();
        } else {
            String minecraftVersion = readString(input, context);
            String loader = readString(input, context);
            String loaderVersion = readString(input, context);
            long modCount = VarInts.readVarUInt63(input);
            context.requireManifestEntries(modCount, "environment mod count");
            Map<String, String> mods = new TreeMap<String, String>();
            for (long index = 0; index < modCount; index++) {
                String modId = readString(input, context);
                String version = readString(input, context);
                if (mods.put(modId, version) != null) {
                    throw new BlueprintFormatException("Environment manifest contains duplicate mod id");
                }
            }
            try {
                environment = EnvironmentManifest.known(minecraftVersion, loader, loaderVersion, mods);
            } catch (IllegalArgumentException exception) {
                throw new BlueprintFormatException("Invalid environment manifest", exception);
            }
        }
        long useCount = VarInts.readVarUInt63(input);
        context.requireManifestEntries(useCount, "adapter use count");
        List<SourceManifest.AdapterUse> uses = new ArrayList<SourceManifest.AdapterUse>();
        for (long index = 0; index < useCount; index++) {
            ContentId adapterId = parseContentId(readString(input, context), "adapter ContentId");
            String contractVersion = readString(input, context);
            long schemaCount = VarInts.readVarUInt63(input);
            context.requireManifestEntries(schemaCount, "adapter schema count");
            List<SchemaRef> schemas = new ArrayList<SchemaRef>();
            for (long schemaIndex = 0; schemaIndex < schemaCount; schemaIndex++) {
                ContentId formatId = parseContentId(readString(input, context), "schema ContentId");
                long version = VarInts.readVarUInt63(input);
                if (version > Integer.MAX_VALUE) {
                    throw new BlueprintFormatException("Schema version exceeds Java integer range");
                }
                schemas.add(new SchemaRef(formatId, (int) version));
            }
            try {
                uses.add(new SourceManifest.AdapterUse(adapterId, contractVersion, schemas));
            } catch (IllegalArgumentException exception) {
                throw new BlueprintFormatException("Invalid adapter use", exception);
            }
        }
        long generation = VarInts.readVarUInt63(input);
        try {
            return new SourceManifest(origin, environment, uses, generation);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid source manifest", exception);
        }
    }

    private static long sourceOriginCode(SourceManifest.CaptureOrigin origin) throws BlueprintFormatException {
        switch (origin) {
            case INTEGRATED_SERVER: return 0L;
            case DEDICATED_SERVER: return 1L;
            case CLIENT: return 2L;
            case UNKNOWN: return 3L;
            default: throw new BlueprintFormatException("Unknown capture origin");
        }
    }

    private static SourceManifest.CaptureOrigin sourceOrigin(long code) throws BlueprintFormatException {
        if (code < 0L || code > 3L) {
            throw new BlueprintFormatException("Unknown capture origin code: " + code);
        }
        switch ((int) code) {
            case 0: return SourceManifest.CaptureOrigin.INTEGRATED_SERVER;
            case 1: return SourceManifest.CaptureOrigin.DEDICATED_SERVER;
            case 2: return SourceManifest.CaptureOrigin.CLIENT;
            case 3: return SourceManifest.CaptureOrigin.UNKNOWN;
            default: throw new BlueprintFormatException("Unknown capture origin code: " + code);
        }
    }

    private static void writeString(OutputStream output, String value) throws IOException {
        Objects.requireNonNull(value, "value");
        ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8
                .newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException exception) {
            throw new BlueprintFormatException("String is not well-formed Unicode", exception);
        }
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        VarInts.writeVarUInt63(output, bytes.length);
        output.write(bytes);
    }

    private static String readString(InputStream input, DecodeContext context) throws IOException {
        long byteLength = VarInts.readVarUInt63(input);
        context.consumeStringBytes(byteLength);
        if (byteLength > Integer.MAX_VALUE) {
            throw new BlueprintFormatException("String byte length exceeds Java array capacity");
        }
        byte[] bytes = new byte[(int) byteLength];
        int offset = 0;
        while (offset < bytes.length) {
            int count = input.read(bytes, offset, bytes.length - offset);
            if (count < 0) {
                throw new BlueprintFormatException("Unexpected end of stream while reading a string");
            }
            if (count == 0) {
                bytes[offset++] = (byte) readRequired(input, "string");
            } else {
                offset += count;
            }
        }
        try {
            return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException exception) {
            throw new BlueprintFormatException("String is not strict UTF-8", exception);
        }
    }

    private static byte[] readBytes(InputStream input, int length, String field) throws IOException {
        byte[] bytes = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = input.read(bytes, offset, length - offset);
            if (count < 0) {
                throw new BlueprintFormatException("Unexpected end of stream while reading " + field);
            }
            if (count == 0) {
                bytes[offset++] = (byte) readRequired(input, field);
            } else {
                offset += count;
            }
        }
        return bytes;
    }

    private static ContentId parseContentId(String value, String field) throws BlueprintFormatException {
        try {
            return ContentId.parse(value);
        } catch (IllegalArgumentException exception) {
            throw new BlueprintFormatException("Invalid " + field, exception);
        }
    }

    private static long readPositiveDimension(InputStream input, DecodeContext context, String name) throws IOException {
        long value = VarInts.readVarUInt63(input);
        if (value <= 0) {
            throw new BlueprintFormatException(name + " must be positive");
        }
        context.requireDimension(value, name);
        return value;
    }

    /**
     * 读一个放置原点分量。
     *
     * <p>编码是「局部坐标 + 1」的非负量，因此这里减 1 还原。原点必须落在对应轴的 {@code [0, size)} 内，
     * 由 {@link club.heiqi.qz_architect.blueprint.model.BlueprintHeader} 构造器统一校验——越界原点会让
     * "以原点对齐锚点"把蓝图放到锚点之外，属必须 fail-fast 的损坏件，故不做静默截断。</p>
     */
    private static long readOrigin(InputStream input, String name) throws IOException {
        long encoded = VarInts.readVarUInt63(input);
        if (encoded == 0) {
            throw new BlueprintFormatException(name + " is encoded as zero, which has no local coordinate");
        }
        // 越界（>= 该轴尺寸）由 BlueprintHeader 构造器按同一次解析出的尺寸校验，这里不做第二套判据
        return encoded - 1L;
    }

    private static int readRequired(InputStream input, String field) throws IOException {
        int value = input.read();
        if (value < 0) {
            throw new BlueprintFormatException("Unexpected end of stream while reading " + field);
        }
        return value;
    }

    private static void validatePadding(BlueprintHeader header, long cellIndex, CubicCell cell)
        throws BlueprintFormatException {
        int validX = validLocalSize(header.getSizeX(), header.getCellX(cellIndex));
        int validY = validLocalSize(header.getSizeY(), header.getCellY(cellIndex));
        int validZ = validLocalSize(header.getSizeZ(), header.getCellZ(cellIndex));
        if (validX == CubicCell.EDGE && validY == CubicCell.EDGE && validZ == CubicCell.EDGE) {
            return;
        }
        for (int y = 0; y < CubicCell.EDGE; y++) {
            for (int z = 0; z < CubicCell.EDGE; z++) {
                for (int x = 0; x < CubicCell.EDGE; x++) {
                    if ((x >= validX || y >= validY || z >= validZ) && cell.getPaletteId(x, y, z) != 0) {
                        throw new BlueprintFormatException(
                            "CubicCell has non-empty padding outside the blueprint AABB at cell " + cellIndex);
                    }
                }
            }
        }
    }

    private static int validLocalSize(long dimension, long cellCoordinate) {
        long cellStart = cellCoordinate * CubicCell.EDGE;
        return (int) Math.min(CubicCell.EDGE, dimension - cellStart);
    }

    /** 同一输入的分步解析会话：累计额度跨全部 cell 保留，完成含严格 EOF 检查。 */
    public static final class CellReader {

        private final InputStream input;
        private final DecodeContext context;
        private final BlueprintHeader header;
        private long next;

        public CellReader(InputStream input, BlueprintDecodePolicy policy) throws IOException {
            this.input = Objects.requireNonNull(input, "input");
            context = new DecodeContext(Objects.requireNonNull(policy, "policy"));
            header = readHeader(input, context);
            context.requireCellCount(header.getCellCount());
        }

        public BlueprintHeader getHeader() {
            return header;
        }

        public CubicCell readNext() throws IOException {
            if (next >= header.getCellCount()) throw new IllegalStateException("No remaining QZBP cell");
            CubicCell cell = readCell(input, context);
            validatePadding(header, next, cell);
            next++;
            return cell;
        }

        public void complete() throws IOException {
            if (next != header.getCellCount()) throw new IllegalStateException("Incomplete QZBP input");
            if (input.read() != -1) throw new BlueprintFormatException("QZBP has trailing bytes");
        }
    }

    /** 仅供已完成全输入校验的索引回读；此处局部复核不取代 CellReader 的累计额度屏障。 */
    static CubicCell readIndexedCell(InputStream input, BlueprintDecodePolicy policy,
        BlueprintHeader header, long index) throws IOException {
        CubicCell cell = readCell(input, new DecodeContext(policy));
        validatePadding(header, index, cell);
        if (input.read() != -1) throw new BlueprintFormatException("Indexed cell has trailing bytes");
        return cell;
    }

    private static final class DecodeContext {

        private final BlueprintDecodePolicy policy;
        private long totalStringBytes;
        private long totalStates;
        private long totalProperties;

        private DecodeContext(BlueprintDecodePolicy policy) {
            this.policy = policy;
        }

        private void requireManifestEntries(long value, String name) throws BlueprintTooLargeException {
            if (value > policy.getMaxManifestEntries()) {
                throw new BlueprintTooLargeException(name + " exceeds decode policy");
            }
        }

        private void requireDimension(long value, String name) throws BlueprintTooLargeException {
            if (value > policy.getMaxDimension()) {
                throw new BlueprintTooLargeException(name + " exceeds decode policy");
            }
        }

        private void requireCellCount(long value) throws BlueprintTooLargeException {
            if (value > policy.getMaxCellCount()) {
                throw new BlueprintTooLargeException("Derived cell count exceeds decode policy");
            }
        }

        private void consumeStringBytes(long amount) throws BlueprintTooLargeException {
            if (amount > policy.getMaxStringBytes()) {
                throw new BlueprintTooLargeException("String byte length exceeds decode policy");
            }
            totalStringBytes = consume(totalStringBytes, amount, policy.getMaxTotalStringBytes(), "string bytes");
        }

        private void consumeStates(long amount) throws BlueprintTooLargeException {
            totalStates = consume(totalStates, amount, policy.getMaxTotalStates(), "states");
        }

        private void consumeProperties(long amount) throws BlueprintTooLargeException {
            if (amount > policy.getMaxPropertiesPerState()) {
                throw new BlueprintTooLargeException("State property count exceeds decode policy");
            }
            totalProperties = consume(totalProperties, amount, policy.getMaxTotalProperties(), "properties");
        }

        private void requireYawSteps(long stepCount) throws BlueprintTooLargeException {
            if (stepCount > policy.getMaxDiscreteYawSteps()) {
                throw new BlueprintTooLargeException("Discrete yaw step count exceeds decode policy");
            }
        }

        /**
         * wire 上的 TileEntity payload 字节上限。
         *
         * <p><b>为什么抛「超限」而不是「畸形」</b>：它是 decode policy 十项之一，超限意味着
         * 「调大 {@code maxTileEntityPayloadBytes} 就能读」，与其他九项同类；归到
         * {@link MalformedBlueprintException} 会让玩家看到「蓝图无效」而不是「去调限额」，方向正好相反
         * （第 76 路审查用探针实证：同一份蓝图把该键调到刚好够就通过、少 1 字节就报无效）。真正的
         * 加固判据——NBT 解压与深度——仍归畸形，见 {@code MinecraftTileEntityDataAdapter}。</p>
         */
        private void requireTileEntityPayloadBytes(long length) throws BlueprintTooLargeException {
            if (length > policy.getMaxTileEntityPayloadBytes()) {
                throw new BlueprintTooLargeException("TileEntity payload byte length exceeds decode policy");
            }
        }

        private static long consume(long current, long amount, long maximum, String name)
            throws BlueprintTooLargeException {
            if (current < 0 || current > maximum || amount < 0 || amount > maximum - current) {
                throw new BlueprintTooLargeException("Total " + name + " exceed decode policy");
            }
            return current + amount;
        }
    }

    private static final class MaterializingSink implements CubicCellSink {

        private Blueprint.Builder builder;
        private Blueprint blueprint;

        @Override
        public void begin(BlueprintHeader header, long cellCount) {
            builder = Blueprint.builder(header);
        }

        @Override
        public void accept(long cellIndex, CubicCell cell) {
            if (builder == null || builder.size() != cellIndex) {
                throw new IllegalStateException("Materializing sink received a non-canonical cell index");
            }
            builder.append(cell);
        }

        @Override
        public void complete() {
            blueprint = builder.build();
        }

        private Blueprint getBlueprint() {
            if (blueprint == null) {
                throw new IllegalStateException("Materializing sink did not complete");
            }
            return blueprint;
        }
    }
}
