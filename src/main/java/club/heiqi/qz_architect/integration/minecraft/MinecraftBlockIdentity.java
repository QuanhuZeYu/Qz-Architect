package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;

/**
 * {@link BlockIdentityResolver} 的平台实现：唯一实现体就是原有的 {@code Block.blockRegistry} 查询。
 *
 * <p><b>行为与端口化之前逐字一致</b>：{@code nameOf} 在注册名为空时返回 null（账本据此抛错），
 * {@code knows} 判存在、{@code blockOf} 判类型——「解不出必须抛、不得静默变空气」这条数据安全判据留在账本里，
 * 不因为抽端口而放宽。</p>
 */
public final class MinecraftBlockIdentity implements BlockIdentityResolver {

    public static final MinecraftBlockIdentity INSTANCE = new MinecraftBlockIdentity();

    private MinecraftBlockIdentity() {}

    @Override
    public String nameOf(Block block) {
        Object name = Block.blockRegistry.getNameForObject(block);
        return name == null ? null : name.toString();
    }

    @Override
    public boolean knows(String blockName) {
        return blockName != null && Block.blockRegistry.containsKey(blockName);
    }

    @Override
    public Block blockOf(String blockName) {
        if (!knows(blockName)) {
            return null;
        }
        Object resolved = Block.blockRegistry.getObject(blockName);
        return resolved instanceof Block ? (Block) resolved : null;
    }
}