package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;
import java.util.Collections;

import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 版本相关的轴、半部、轨道形状、藤蔓连接与蘑菇面纹理解码。 */
final class ForgeShapeStateCodec {

    private ForgeShapeStateCodec() {}

    static SemanticValue decode(String identity, Kind kind, int meta) {
        ForgeSpatialStateFields f = new ForgeSpatialStateFields();
        switch (kind) {
            case ISOTROPIC:
                if ("minecraft:dirt".equals(identity) && meta == 2) f.upright();
                return f.number("variant", meta)
                    .value();
            case UPRIGHT:
            case CONNECTED:
                return f.upright()
                    .number("variant", meta)
                    .value();
            case FIXED:
                return f.upright()
                    .text("facing", "north")
                    .text("attachment", "east")
                    .number("variant", meta)
                    .value();
            case SLAB:
                return f.text("half", (meta & 8) == 0 ? "bottom" : "top")
                    .number("variant", meta & 7)
                    .value();
            case PILLAR:
                if ((meta & 12) == 12) return f.text("surface", "bark")
                    .number("variant", meta & 3)
                    .value();
                return f.text("axis", new String[] { "y", "x", "z" }[(meta & 12) >> 2])
                    .number("variant", meta & 3)
                    .value();
            case QUARTZ:
                if (meta >= 2 && meta <= 4) return f.text("axis", new String[] { "y", "x", "z" }[meta - 2])
                    .text("surface", "pillar")
                    .value();
                return f.upright()
                    .number("variant", meta)
                    .value();
            case PORTAL:
                if ((meta & 3) != 1 && (meta & 3) != 2) return null;
                return f.upright()
                    .text("axis", (meta & 3) == 1 ? "x" : "z")
                    .number("variant", meta & 12)
                    .value();
            case VINE:
                ArrayList<String> faces = new ArrayList<>();
                String[] directions = { "south", "west", "north", "east" };
                for (int bit = 0; bit < 4; bit++) if ((meta & (1 << bit)) != 0) faces.add(directions[bit]);
                Collections.sort(faces);
                return f.upright()
                    .text("connections", String.join(",", faces))
                    .value();
            case RAIL:
                return rail(identity, meta, f);
            case MUSHROOM:
                return mushroom(meta, f);
            default:
                return null;
        }
    }

    private static SemanticValue rail(String identity, int meta, ForgeSpatialStateFields f) {
        boolean powered = !"minecraft:rail".equals(identity);
        int shape = powered ? meta & 7 : meta;
        if (shape > (powered ? 5 : 9)) return null;
        f.upright()
            .number("variant", powered ? meta & 8 : 0);
        if (shape < 2)
            return f
                .text(
                    "connections",
                    shape == 0 ? VanillaSpatialState.faces("north", "south")
                        : VanillaSpatialState.faces("east", "west"))
                .value();
        if (shape < 6) {
            String rise = new String[] { "east", "west", "north", "south" }[shape - 2];
            return f
                .text(
                    "connections",
                    shape < 4 ? VanillaSpatialState.faces("east", "west") : VanillaSpatialState.faces("north", "south"))
                .text("rise", rise)
                .value();
        }
        String[][] corners = { { "east", "south" }, { "west", "south" }, { "west", "north" }, { "east", "north" } };
        return f.text("connections", VanillaSpatialState.faces(corners[shape - 6]))
            .value();
    }

    private static SemanticValue mushroom(int meta, ForgeSpatialStateFields f) {
        ArrayList<String> caps = new ArrayList<>();
        ArrayList<String> stems = new ArrayList<>();
        if (meta >= 1 && meta <= 9) {
            caps.add("up");
            if (meta <= 3) caps.add("north");
            if (meta >= 7) caps.add("south");
            if (meta == 1 || meta == 4 || meta == 7) caps.add("west");
            if (meta == 3 || meta == 6 || meta == 9) caps.add("east");
        } else if (meta == 10) Collections.addAll(stems, "north", "south", "west", "east");
        else if (meta == 14) Collections.addAll(caps, ForgeSpatialStateFields.SIDES);
        else if (meta == 15) Collections.addAll(stems, ForgeSpatialStateFields.SIDES);
        Collections.sort(caps);
        Collections.sort(stems);
        return f.text("caps", String.join(",", caps))
            .text("stem_faces", String.join(",", stems))
            .number("variant", meta == 0 || meta == 11 || meta == 12 || meta == 13 ? meta : 0)
            .value();
    }
}
