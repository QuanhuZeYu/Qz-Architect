package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;

import club.heiqi.qz_architect.client.PreviewPart;

/** 模组模型只消费当前格位与独立快照；图集、材质和资源模型沿宿主资源重载更新。 */
final class MalisisDoorsModelContext {

    final String identity;
    final Block block;
    final int metadata;
    final NBTTagCompound data;
    final BlockAccess access;
    final ModelContext context;
    final VanillaBlockAppearance models;
    private final int copyDepth;

    MalisisDoorsModelContext(String identity, BlockAccess.State state, PreviewPart part, PreviewPart.Cell cell,
        boolean terrain, VanillaBlockAppearance models) {
        this.identity = identity;
        block = state.block;
        metadata = state.metadata;
        access = new BlockAccess(part, terrain);
        context = new ModelContext(cell.x, cell.y, cell.z);
        this.models = models;
        copyDepth = 0;
        data = MalisisDoorsSnapshot.data(part.appearanceData.get(new PreviewPart.Key(cell.x, cell.y, cell.z)));
    }

    private MalisisDoorsModelContext(MalisisDoorsModelContext parent, Block copied, int metadata,
        NBTTagCompound fields) {
        identity = Block.blockRegistry.getNameForObject(copied);
        block = copied;
        this.metadata = metadata;
        data = fields;
        context = parent.context;
        models = parent.models;
        copyDepth = parent.copyDepth + 1;
        access = parent.access.carried(context, copied, metadata, fields);
    }

    boolean appendCopied(AppearanceMesh.Builder output, Block copied, int copiedMetadata) {
        if (copied == null || copied == Blocks.air || copyDepth >= 8) return false;
        NBTTagCompound fields = data.getCompoundTag("copiedTileEntity");
        String name = Block.blockRegistry.getNameForObject(copied);
        if (club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.source(name) != null && copied.getClass()
            .getName()
            .startsWith("net.malisis.doors.")) {
            MalisisDoorsModelContext child = new MalisisDoorsModelContext(this, copied, copiedMetadata, fields);
            return MalisisDoorsDoorModels.append(child, output) || MalisisDoorsSpecialModels.append(child, output);
        }
        return new CarriedGhostModel(models, access).append(context, output, copied, copiedMetadata, fields);
    }

    IIcon icon(String texture) {
        return MalisisDoorsResources.icon(texture);
    }

    IIcon icon(Block material, int metadata, int side) {
        if (material == null || material == Blocks.air) throw new ModelUnavailable();
        IIcon result = material.getIcon(side, metadata);
        if (result == null) throw new ModelUnavailable();
        return result;
    }

    Block material(String key) {
        return material(data, key);
    }

    Block material(NBTTagCompound fields, String key) {
        if (fields == null || !fields.hasKey(key)) return null;
        if (fields.hasKey(key + "Identity", 8)) return Block.getBlockFromName(fields.getString(key + "Identity"));
        if (fields.hasKey(key, 8)) return Block.getBlockFromName(fields.getString(key));
        return Block.getBlockById(fields.getInteger(key));
    }

    void box(AppearanceMesh.Builder output, IIcon icon, double minX, double minY, double minZ, double maxX, double maxY,
        double maxZ) {
        VanillaGhostGeometry.box(context, output, icon, minX, minY, minZ, maxX, maxY, maxZ);
    }

    AppearanceMesh obj(String resource, String group, IIcon icon) {
        return MalisisDoorsResources.obj(resource, group, icon);
    }

    void requireModel(boolean available) {
        if (!available) throw new ModelUnavailable();
    }

    void transform(AppearanceMesh.Builder target, AppearanceMesh source, double[] matrix) {
        if (matrix.length != 12) throw new IllegalArgumentException("模型变换需要三行四列");
        double determinant = matrix[0] * (matrix[5] * matrix[10] - matrix[6] * matrix[9])
            - matrix[1] * (matrix[4] * matrix[10] - matrix[6] * matrix[8])
            + matrix[2] * (matrix[4] * matrix[9] - matrix[5] * matrix[8]);
        for (int quad = 0; quad < source.getVertexCount(); quad += 4) {
            for (int corner = 0; corner < 4; corner++) {
                int vertex = quad + (determinant < 0 ? 3 - corner : corner);
                double x = source.get(vertex, 0), y = source.get(vertex, 1), z = source.get(vertex, 2);
                target.vertex(
                    (float) (matrix[0] * x + matrix[1] * y + matrix[2] * z + matrix[3]),
                    (float) (matrix[4] * x + matrix[5] * y + matrix[6] * z + matrix[7]),
                    (float) (matrix[8] * x + matrix[9] * y + matrix[10] * z + matrix[11]),
                    source.get(vertex, 3),
                    source.get(vertex, 4),
                    source.get(vertex, 5),
                    source.get(vertex, 6),
                    source.get(vertex, 7),
                    source.get(vertex, 8));
            }
        }
    }

    /** 缺能力由本适配器捕获并返回空模型，其余异常由上层携上下文报告。 */
    static final class ModelUnavailable extends VanillaBlockAppearance.Unavailable {

        private static final long serialVersionUID = 1L;

        ModelUnavailable() {
            super("模型或材质资源暂不可用");
        }

        ModelUnavailable(String message) {
            super(message);
        }
    }
}
