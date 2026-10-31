package club.heiqi.qz_architect.platform.forge.content;

import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 1.7.10 朝向、附着与多方块各半部的数值编码。未分配状态返回 null，恢复保留来源。 */
final class ForgeDirectionalStateCodec {

    private ForgeDirectionalStateCodec() {}

    static SemanticValue decode(String identity, Kind kind, int meta) {
        ForgeSpatialStateFields f = new ForgeSpatialStateFields();
        int direction = meta & 7;
        switch (kind) {
            case HORIZONTAL:
                if (meta < 2 || meta > 5) return null;
                return f.upright()
                    .text("facing", ForgeSpatialStateFields.SIDES[meta])
                    .value();
            case SIX_WAY:
                if (direction > 5) return null;
                return f.text("facing", ForgeSpatialStateFields.SIDES[direction])
                    .number("variant", meta & 8)
                    .value();
            case HOPPER:
                if (direction == 1 || direction > 5) return null;
                return f.upright()
                    .text("facing", ForgeSpatialStateFields.SIDES[direction])
                    .number("variant", meta & 8)
                    .value();
            case FOUR_WAY:
                return f.upright()
                    .text("facing", ForgeSpatialStateFields.HORIZONTAL[meta & 3])
                    .number("variant", meta & 12)
                    .value();
            case STAIRS:
                if (meta > 7) return null;
                return f.text("facing", new String[] { "east", "west", "south", "north" }[meta & 3])
                    .text("half", (meta & 4) == 0 ? "bottom" : "top")
                    .value();
            case BED:
                return f.upright()
                    .text("facing", ForgeSpatialStateFields.HORIZONTAL[meta & 3])
                    .text("role", (meta & 8) == 0 ? "foot" : "head")
                    .flag("occupied", (meta & 4) != 0)
                    .value();
            case DOOR:
                f.upright()
                    .text("role", (meta & 8) == 0 ? "lower" : "upper");
                if ((meta & 8) != 0) return f.text("hinge", (meta & 1) == 0 ? "left" : "right")
                    .number("variant", meta & 6)
                    .value();
                return f.text("facing", new String[] { "east", "south", "west", "north" }[meta & 3])
                    .flag("open", (meta & 4) != 0)
                    .value();
            case PLANT:
                f.upright()
                    .text("role", (meta & 8) == 0 ? "lower" : "upper");
                if ((meta & 8) == 0) return f.number("variant", meta & 7)
                    .value();
                // 上半低位由放置者 yaw 写入，在 1.7.10 中属于渲染忽略的来源位，按 variant 保留。
                return f.number("variant", meta & 7)
                    .value();
            case TORCH:
                if (meta < 1 || meta > 5) return null;
                return f.text("attachment", new String[] { "", "west", "east", "north", "south", "down" }[meta])
                    .text("up", "up")
                    .value();
            case BUTTON:
                if (direction < 1 || direction > 4) return null;
                return f.text("attachment", new String[] { "", "west", "east", "north", "south" }[direction])
                    .upright()
                    .flag("powered", (meta & 8) != 0)
                    .value();
            case LEVER:
                // 拉杆的可编码姿态由安装面与柄轴共同确定，二者随空间变换一同匹配。
                String[] attachment = { "up", "west", "east", "north", "south", "down", "down", "up" };
                String[] axis = { "x", "y", "y", "y", "y", "z", "x", "z" };
                String[] tangent = { "east", "up", "up", "up", "up", "south", "east", "south" };
                // 柄偏转有符号；反向柄若需改动 powered 才能表达，则整体保留来源及红石状态。
                return f.text("attachment", attachment[direction])
                    .text("lever_axis", axis[direction])
                    .text("tangent", tangent[direction])
                    .flag("powered", (meta & 8) != 0)
                    .value();
            case SIGN:
                return f.upright()
                    .number("heading_half_degrees", meta * 45)
                    .value();
            case SKULL:
                if (direction < 1 || direction > 5) return null;
                return f.upright()
                    .text("attachment", new String[] { "", "down", "south", "north", "east", "west" }[direction])
                    .number("variant", meta & 8)
                    .value();
            case ANVIL:
                return f.upright()
                    .text("facing", ForgeSpatialStateFields.HORIZONTAL[meta & 3])
                    .number("variant", meta & 12)
                    .value();
            case TRAPDOOR:
                return f.text("facing", new String[] { "south", "north", "east", "west" }[meta & 3])
                    .text("half", (meta & 8) == 0 ? "bottom" : "top")
                    .flag("open", (meta & 4) != 0)
                    .value();
            default:
                return null;
        }
    }
}
