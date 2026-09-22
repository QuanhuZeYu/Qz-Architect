package club.heiqi.qz_architect.server;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.DecodeLimits;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;

/** BUILD 与独立预算共享的 TE 信任边界；计价器解码之前必须通过同一限额校验。 */
final class PlacementTileEntityValidation {

    private PlacementTileEntityValidation() {}

    static void validatePayload(MinecraftTileEntityDataAdapter adapter, TileEntityData data) throws IOException {
        int[] limits = DecodeLimits.current();
        adapter.validate(data, limits[0], limits[1]);
    }

    static void validate(MinecraftTileEntityDataAdapter adapter, ResolvedState state, TileEntityData data)
        throws IOException {
        validatePayload(adapter, data);
        // 限额与缺失载荷的拒绝策略留在共享入口；宿主仅报告当前状态的 TE 能力。
        if (data == null && adapter.hasTileEntity(state)) {
            throw new IllegalArgumentException("Blueprint omits required TileEntity NBT");
        }
    }
}
