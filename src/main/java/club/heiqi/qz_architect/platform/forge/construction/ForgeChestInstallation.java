package club.heiqi.qz_architect.platform.forge.construction;

import java.util.List;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionCapability.Placement;
import club.heiqi.qz_architect.core.content.SemanticFields;

/** 箱体回调只允许影响本动作声明的合法同型配对，组外容器保持现场。 */
final class ForgeChestInstallation {

    private ForgeChestInstallation() {}

    private static boolean chest(String identity) {
        return identity.equals("minecraft:chest") || identity.equals("minecraft:trapped_chest");
    }

    static String problem(List<Placement> members, List<int[]> positions, Placement member, int[] position) {
        int adjacent = 0;
        String facing = SemanticFields.text(member.state, "facing");
        for (int index = 0; index < members.size(); index++) {
            Placement other = members.get(index);
            int[] p = positions.get(index);
            if (other == member || !other.identity.equals(member.identity) || p[1] != position[1]) continue;
            int dx = p[0] - position[0], dz = p[2] - position[2];
            if (Math.abs(dx) + Math.abs(dz) != 1) continue;
            if (++adjacent > 1) return "箱体安装组存在多个同型邻箱";
            if (!java.util.Objects.equals(facing, SemanticFields.text(other.state, "facing")))
                return "双箱安装朝向不一致";
            boolean acrossX = "north".equals(facing) || "south".equals(facing);
            boolean acrossZ = "east".equals(facing) || "west".equals(facing);
            if (!(acrossX && dx != 0 || acrossZ && dz != 0)) return "双箱安装配对轴与朝向不兼容";
        }
        return "";
    }

    static boolean contains(List<Placement> members, List<int[]> positions, String identity, int x, int y, int z) {
        for (int index = 0; index < members.size(); index++) {
            int[] p = positions.get(index);
            if (members.get(index).identity.equals(identity) && p[0] == x && p[1] == y && p[2] == z) return true;
        }
        return false;
    }

    static void orient(WorldServer world, List<Placement> members, List<int[]> positions, int[] metadata) {
        for (int index = 0; index < members.size(); index++) {
            Placement member = members.get(index);
            if (!chest(member.identity)) continue;
            int[] p = positions.get(index);
            if (!member.identity.equals(net.minecraft.block.Block.blockRegistry.getNameForObject(
                world.getBlock(p[0], p[1], p[2])))) continue;
            world.setBlockMetadataWithNotify(p[0], p[1], p[2], metadata[index], 0);
        }
    }
}
