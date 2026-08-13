package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** Current QZBP v2 reader and writer. */
public final class QzbpCodec {

    private QzbpCodec() {}

    public static void write(final Blueprint blueprint, OutputStream output) throws IOException {
        Objects.requireNonNull(blueprint, "blueprint");
        write(blueprint.getHeader(), new QzbpBinaryCodec.CubicCellSource() {

            @Override
            public club.heiqi.qz_architect.blueprint.model.CubicCell get(long cellIndex) {
                return blueprint.getCell(cellIndex);
            }
        }, output);
    }

    public static void write(
        BlueprintHeader header,
        QzbpBinaryCodec.CubicCellSource source,
        OutputStream output) throws IOException {
        QzbpBinaryCodec.writeLatest(header, source, output);
    }

    public static Blueprint read(InputStream input, BlueprintDecodePolicy policy) throws IOException {
        Blueprint blueprint = QzbpBinaryCodec.readLatest(input, policy);
        requireEof(input);
        return blueprint;
    }

    public static BlueprintHeader readTo(
        InputStream input,
        BlueprintDecodePolicy policy,
        QzbpBinaryCodec.CubicCellSink sink) throws IOException {
        BlueprintHeader header = QzbpBinaryCodec.readLatestTo(input, policy, sink);
        requireEof(input);
        return header;
    }

    /**
     * 仅解析头部（MAGIC/version/id/name/尺寸），不消费 cell 区。用于浏览器列表等轻量显示名读取；
     * 头部损坏或 name 非法时抛 {@link BlueprintFormatException}（调用方按需回退）。
     */
    public static BlueprintHeader readHeader(InputStream input, BlueprintDecodePolicy policy) throws IOException {
        return QzbpBinaryCodec.readLatestHeader(input, policy);
    }

    public static StreamingWriter streamingWriter(BlueprintHeader header, OutputStream output) throws IOException {
        return new StreamingWriter(header, output);
    }

    private static void requireEof(InputStream input) throws IOException {
        if (input.read() != -1) {
            throw new BlueprintFormatException("QZBP has trailing bytes");
        }
    }

    /** Incrementally emits one canonical QZBP v2 cell without buffering the complete Blueprint object. */
    public static final class StreamingWriter {

        private final BlueprintHeader header;
        private final OutputStream output;
        private long cellIndex;
        private boolean complete;

        private StreamingWriter(BlueprintHeader header, OutputStream output) throws IOException {
            this.header = Objects.requireNonNull(header, "header");
            this.output = Objects.requireNonNull(output, "output");
            QzbpBinaryCodec.writeLatestHeader(header, output);
        }

        public void append(CubicCell cell) throws IOException {
            if (complete || cellIndex >= header.getCellCount()) {
                throw new IllegalStateException("QZBP streaming writer cannot accept another cell");
            }
            QzbpBinaryCodec.writeLatestCell(header, cellIndex, cell, output);
            cellIndex++;
        }

        public void complete() throws IOException {
            if (complete || cellIndex != header.getCellCount()) {
                throw new IllegalStateException("QZBP streaming writer is incomplete");
            }
            output.flush();
            complete = true;
        }
    }
}
