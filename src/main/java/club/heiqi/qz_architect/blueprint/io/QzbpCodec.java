package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** QZBP v3 reader and writer; all paths preserve the captured source manifest. */
public final class QzbpCodec {

    private QzbpCodec() {}

    public static void write(final Blueprint blueprint, OutputStream output) throws IOException {
        write(blueprint, output, BlueprintDecodePolicy.defaultPolicy());
    }

    public static void write(final Blueprint blueprint, OutputStream output, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(blueprint, "blueprint");
        write(blueprint.getHeader().withSource(blueprint.getSource()), new QzbpBinaryCodec.CubicCellSource() {

            @Override
            public club.heiqi.qz_architect.blueprint.model.CubicCell get(long cellIndex) {
                return blueprint.getCell(cellIndex);
            }
        }, output, policy);
    }

    public static void write(
        BlueprintHeader header,
        QzbpBinaryCodec.CubicCellSource source,
        OutputStream output) throws IOException {
        write(header, source, output, BlueprintDecodePolicy.defaultPolicy());
    }

    public static void write(BlueprintHeader header, QzbpBinaryCodec.CubicCellSource source,
        OutputStream output, BlueprintDecodePolicy policy) throws IOException {
        QzbpBinaryCodec.writeLatest(header, source, output, policy);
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
     * 仅解析头部（MAGIC/version/id/name/尺寸/SourceManifest），不消费 cell 区。用于浏览器列表等轻量显示名读取；
     * 头部损坏或 name 非法时抛 {@link BlueprintFormatException}（调用方按需回退）。
     */
    public static BlueprintHeader readHeader(InputStream input, BlueprintDecodePolicy policy) throws IOException {
        return QzbpBinaryCodec.readLatestHeader(input, policy);
    }

    public static StreamingWriter streamingWriter(BlueprintHeader header, OutputStream output) throws IOException {
        return streamingWriter(header, output, BlueprintDecodePolicy.defaultPolicy());
    }

    public static StreamingWriter streamingWriter(BlueprintHeader header, OutputStream output,
        BlueprintDecodePolicy policy) throws IOException {
        return new StreamingWriter(header, output, policy);
    }

    private static void requireEof(InputStream input) throws IOException {
        if (input.read() != -1) {
            throw new BlueprintFormatException("QZBP has trailing bytes");
        }
    }

    /** Incrementally emits one canonical QZBP v3 cell without buffering the complete Blueprint object. */
    public static final class StreamingWriter {

        private final BlueprintHeader header;
        private final OutputStream output;
        private final BlueprintDecodePolicy policy;
        private long cellIndex;
        private boolean complete;

        private StreamingWriter(BlueprintHeader header, OutputStream output, BlueprintDecodePolicy policy) throws IOException {
            this.policy = Objects.requireNonNull(policy, "policy");
            this.header = Objects.requireNonNull(header, "header");
            this.output = Objects.requireNonNull(output, "output");
            QzbpBinaryCodec.writeLatestHeader(header, output, policy);
        }

        public void append(CubicCell cell) throws IOException {
            if (complete || cellIndex >= header.getCellCount()) {
                throw new IllegalStateException("QZBP streaming writer cannot accept another cell");
            }
            QzbpBinaryCodec.writeLatestCell(header, cellIndex, cell, output, policy);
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
