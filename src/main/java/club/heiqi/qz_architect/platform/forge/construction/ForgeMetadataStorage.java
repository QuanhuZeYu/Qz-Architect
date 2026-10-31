package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** 使用当前宿主的独立存储验证状态保真；每个用途持有自己的实例。 */
final class ForgeMetadataStorage {

    private final ExtendedBlockStorage scratch = new ExtendedBlockStorage(0, false);

    void require(String identity, int metadata) throws IOException {
        // GTNH 的 EndlessIDs 扩展 metadata；实际读写结果决定容量，校验发生在世界写入前。
        scratch.setExtBlockMetadata(0, 0, 0, metadata);
        int stored = scratch.getExtBlockMetadata(0, 0, 0);
        if (stored != metadata) {
            throw new IOException("宿主存储状态容量不足：" + identity + " metadata=" + metadata + "，实际存储=" + stored);
        }
    }
}
