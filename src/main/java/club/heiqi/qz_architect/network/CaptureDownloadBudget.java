package club.heiqi.qz_architect.network;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.client.placement.ClientDecodePolicies;

/**
 * 捕获下载的接收预算：正文入暂存前检查，恢复的旧片也计入同一份预算。
 * 不改变业务片边界；服务端 cellsPerShard 仍是唯一片形状来源，与执行段无关。
 */
final class CaptureDownloadBudget {

    private static final int STREAM_BYTES = 1 << 30;
    // 与 CaptureReception.assemble 的最终 byte[] 表示能力同界；上传意愿不能限制创建或下载。
    private static final long ASSEMBLED_BYTES = Integer.MAX_VALUE;
    // driver 的缺片数组每项一个 int；元数据不能凭小正文撬动无界编排分配。
    private static final int MAX_DOWNLOAD_SHARDS = 1 << 20;
    private final CaptureReception reception;
    private final long cellCount;
    private long bytes;

    private CaptureDownloadBudget(CaptureReception reception, long cellCount, long bytes) {
        this.reception = reception; this.cellCount = cellCount; this.bytes = bytes;
    }

    static int metadataLimit() { return STREAM_BYTES; }
    static int shardLimit() { return STREAM_BYTES; }

    /** 在 CaptureReception 的位图 / driver 的缺片数组分配之前验证元数据。 */
    static int requireMetadata(BlueprintCaptureProtocol.CaptureMetadata metadata) throws IOException {
        BlueprintHeader header = readHeader(metadata.getHeaderBytes());
        int count = metadata.getShardCount();
        if (count <= 0 || count > MAX_DOWNLOAD_SHARDS || count > header.getCellCount()) {
            throw new BlueprintTooLargeException("Capture shard count exceeds its receive budget");
        }
        return count;
    }

    static CaptureDownloadBudget open(BlueprintCaptureProtocol.CaptureMetadata metadata, CaptureReception reception)
        throws IOException {
        byte[] headerBytes = metadata.getHeaderBytes();
        BlueprintHeader header = readHeader(headerBytes);
        CaptureDownloadBudget budget = new CaptureDownloadBudget(reception, header.getCellCount(), headerBytes.length);
        // open 已逐片验证 CRC；这里仅统计已验证暂存的 payload，绝不再把整片读进堆。
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(reception.directory(), "shard-*.bin")) {
            for (Path path : paths) {
                byte[] prefix = new byte[64];
                int length = 0;
                try (InputStream input = Files.newInputStream(path)) {
                    while (length < prefix.length) {
                        int read = input.read(prefix, length, prefix.length - length);
                        if (read < 0) break;
                        length += read;
                    }
                }
                byte[] encoded = java.util.Arrays.copyOf(prefix, length);
                ShardHeader shard = ShardHeader.decode(encoded);
                budget.require(shard);
                budget.bytes += shard.payloadBytes();
            }
        }
        return budget;
    }

    private static BlueprintHeader readHeader(byte[] bytes) throws IOException {
        if (bytes.length > STREAM_BYTES) throw new BlueprintTooLargeException("Capture header exceeds stream byte budget");
        ByteArrayInputStream input = new ByteArrayInputStream(bytes);
        BlueprintHeader header = QzbpCodec.readHeader(input, ClientDecodePolicies.listingRead(bytes.length));
        if (input.available() != 0) throw new IOException("Capture header has trailing bytes");
        return header;
    }

    private void require(ShardHeader header) throws IOException {
        if (header.fromCell() < 0L || header.toCell() <= header.fromCell() || header.toCell() > cellCount) {
            throw new IOException("Capture shard cell range is outside metadata");
        }
        if (header.payloadBytes() > ASSEMBLED_BYTES - bytes) {
            throw new BlueprintTooLargeException("Capture download exceeds byte budget");
        }
    }

    ShardReceptionDriver.Reply guard(final int index, final ShardReceptionDriver.Reply reply) {
        return new ShardReceptionDriver.Reply() {
            @Override public void frame(byte[] frame) {
                final ShardHeader header;
                try {
                    header = ShardHeader.decode(frame);
                    if (frame.length - header.headerBytes() != header.payloadBytes()) {
                        throw new IOException("Capture shard payload length mismatch");
                    }
                    require(header);
                } catch (IOException | RuntimeException failure) {
                    reply.failure(failure);
                    return;
                }
                boolean received = reception.isReceived(index);
                reply.frame(frame);
                // 只有 reception 确认落盘才记账；CRC 或 I/O 失败的重试不重复消费预算。
                if (!received && reception.isReceived(index)) bytes += header.payloadBytes();
            }
            @Override public void failure(Throwable failure) { reply.failure(failure); }
        };
    }
}
