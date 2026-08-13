package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldSettings;

/**
 * 根据权威的服务端 GameType 选择放置模式适配器。三种实现均无状态，
 * 以单例共享。
 */
public final class PlacementModeAdapterFactory {

    private PlacementModeAdapterFactory() {}

    public static PlacementModeAdapter forPlayer(EntityPlayerMP player) {
        Objects.requireNonNull(player, "player");
        return forGameType(player.theItemInWorldManager.getGameType());
    }

    /** 纯 GameType 重载，供无法构造 EntityPlayerMP 的单元测试使用。 */
    public static PlacementModeAdapter forGameType(WorldSettings.GameType gameType) {
        Objects.requireNonNull(gameType, "gameType");
        switch (gameType) {
            case CREATIVE:
                return CreativeModeAdapter.INSTANCE;
            case ADVENTURE:
                return AdventureModeAdapter.INSTANCE;
            default:
                return SurvivalModeAdapter.INSTANCE;
        }
    }
}
