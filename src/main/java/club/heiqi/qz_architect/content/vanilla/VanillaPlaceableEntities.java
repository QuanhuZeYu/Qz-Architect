package club.heiqi.qz_architect.content.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 可生存摆放实体的自足语义；来源资料不参与现场相等，记录身份独立于占用坐标。 */
public final class VanillaPlaceableEntities implements ContentSemantics.Capability {
    public static final String PAINTING = "minecraft:painting", FRAME = "minecraft:item_frame";
    public static final List<String> IDENTITIES = Collections.unmodifiableList(Arrays.asList(PAINTING, FRAME));
    public static final int[] NORMAL_X = { 0, -1, 0, 1 }, NORMAL_Z = { 1, 0, -1, 0 };

    public static void install() {
        VanillaPlaceableEntities capability = new VanillaPlaceableEntities();
        for (String identity : IDENTITIES) ContentSemantics.register(identity, "qz:vanilla_entity", null, capability);
    }

    @Override public ConstructionData.Interpretation interpret(ContentRecord record) throws IOException {
        SemanticValue state = SemanticFields.get(record.value, "data");
        if (state == null) state = record.value;
        state = SemanticFields.without(state, "source");
        state = SemanticFields.with(state, "pose", EntityPose.fromRecord(record.value));
        String problem = SemanticFields.text(state, "semantic_gap");
        for (String field : state.propertyValues().keySet())
            if (!Arrays.asList("anchor", "direction", "width", "height", "pose", "motive", "rotation", "item", "semantic_gap").contains(field))
                problem = "实体存在尚未解释的正式字段：" + field;
        int direction = SemanticFields.integer(state, "direction", -1);
        if (direction < 0 || direction > 3 || SemanticFields.get(state, "anchor") == null)
            problem = "悬挂实体缺少挂载锚点或方向";
        if (PAINTING.equals(record.contract) && (SemanticFields.text(state, "motive") == null
            || SemanticFields.integer(state, "width", 0) <= 0 || SemanticFields.integer(state, "height", 0) <= 0))
            problem = "画缺少正式画幅";
        int rotation = SemanticFields.integer(state, "rotation", 0);
        if (FRAME.equals(record.contract) && (rotation < 0 || rotation > 3)) problem = "展示物旋转超出四档范围";
        List<ConstructionData.Material> materials = new ArrayList<>();
        materials.add(new ConstructionData.Material(record.contract, 0, 1));
        SemanticValue item = SemanticFields.get(state, "item");
        if (item != null) {
            String identity = SemanticFields.text(item, "identity");
            int damage = SemanticFields.integer(item, "damage", -1);
            if (identity == null || damage < 0 || SemanticFields.integer(item, "count", 0) != 1)
                problem = "展示物不是一件可解释的精确物品";
            for (String field : item.propertyValues().keySet())
                if (!Arrays.asList("identity", "damage", "count", "has_nbt", "properties", "source", "plain").contains(field))
                    problem = "展示物包含尚未解释的正式字段：" + field;
            // 精确物品语义保留在item；平台材料边界由同一properties生成规范Key，不保存第二份可漂移字节。
        }
        return new ConstructionData.Interpretation(record.contract, state, false, materials, Collections.emptyList(), "", null,
            false, problem, state, new int[] { 1, 2, 3 }, Collections.emptyList(), SemanticValue.properties(), problem == null);
    }

    @Override public SemanticValue transform(ContentSemantics context, String identity, SemanticValue state,
        SpatialTransform transform) throws IOException {
        int direction = SemanticFields.integer(state, "direction", -1);
        if (direction < 0 || direction > 3 || !sameOrientation(
            EntityPose.from(0, 0, 0, yaw(direction), 0), SemanticFields.get(state, "pose"))) return null;
        double[] normal = transform.direction(NORMAL_X[direction], 0, NORMAL_Z[direction]), up = transform.direction(0, 1, 0);
        if (up[0] != 0 || up[1] != 1 || up[2] != 0 || normal[1] != 0) return null;
        int next = -1;
        for (int i = 0; i < 4; i++) if (normal[0] == NORMAL_X[i] && normal[2] == NORMAL_Z[i]) next = i;
        if (next < 0) return null;
        double[] tangent = transform.direction(NORMAL_Z[direction], 0, -NORMAL_X[direction]);
        int handedness = (int) (tangent[0] * NORMAL_Z[next] - tangent[2] * NORMAL_X[next]);
        long[] anchor = anchor(state), target = transform.cell(anchor[0], anchor[1], anchor[2]);
        int width = SemanticFields.integer(state, "width", 9), height = SemanticFields.integer(state, "height", 9);
        if (offset(width) != 0 && handedness < 0) { target[0] -= NORMAL_Z[next]; target[2] += NORMAL_X[next]; }
        double[] position = center(target, next, width, height), before = EntityPose.position(SemanticFields.get(state, "pose")),
            expected = transform.point(before[0], before[1], before[2]);
        for (int i = 0; i < 3; i++) if (position[i] != expected[i]) return null;
        SemanticValue result = SemanticFields.with(state, "anchor", anchor(target));
        result = SemanticFields.with(result, "direction", SemanticValue.intValue(next));
        result = SemanticFields.with(result, "pose", EntityPose.from(position[0], position[1], position[2], yaw(next), 0));
        if (FRAME.equals(identity)) result = SemanticFields.with(result, "rotation",
            SemanticValue.intValue(Math.floorMod(handedness * SemanticFields.integer(state, "rotation", 0), 4)));
        return result;
    }

    public static long[] anchor(SemanticValue state) throws IOException {
        SemanticValue anchor = SemanticFields.get(state, "anchor");
        if (anchor == null || anchor.type != SemanticValue.Type.LIST || anchor.list().size() != 3)
            throw new IOException("实体挂载锚点不是三个整数坐标");
        long[] result = new long[3];
        for (int i = 0; i < 3; i++) {
            if (anchor.list().get(i).type != SemanticValue.Type.LONG) throw new IOException("实体锚点需要LONG");
            result[i] = anchor.list().get(i).bits();
        }
        return result;
    }
    public static SemanticValue anchor(long[] value) {
        return SemanticValue.list(Arrays.asList(SemanticValue.longValue(value[0]), SemanticValue.longValue(value[1]), SemanticValue.longValue(value[2])));
    }
    /** 正式轴需要精确保真；不以角度容差吞掉微小roll或pitch。 */
    public static boolean sameOrientation(SemanticValue wanted, SemanticValue actual) throws IOException {
        double[][] a = { EntityPose.right(wanted), EntityPose.up(wanted), EntityPose.forward(wanted) },
            b = { EntityPose.right(actual), EntityPose.up(actual), EntityPose.forward(actual) };
        for (int axis = 0; axis < 3; axis++) for (int n = 0; n < 3; n++)
            if (a[axis][n] != b[axis][n]) return false;
        return true;
    }

    /** 宿主角度自身按360度周期等价；仅接收水平墙面规范方向。 */
    public static boolean matchesRotation(int direction, float yaw, float pitch) {
        if (direction < 0 || direction > 3 || !Float.isFinite(yaw) || !Float.isFinite(pitch)) return false;
        float remainder = yaw % 360;
        return (remainder == yaw(direction) || remainder == yaw(direction) - 360) && pitch % 360 == 0;
    }

    public static float yaw(int direction) { return direction == 0 ? 180 : direction == 2 ? 0 : direction * 90; }
    private static float offset(int pixels) { return pixels == 32 || pixels == 64 ? .5F : 0; }
    public static double[] center(long[] anchor, int direction, int width, int height) {
        // 保持1.7.10宿主float运算的可表达精度，整数锚点不替代实际连续位置。
        float x = (float) anchor[0] + .5F, y = (float) anchor[1] + .5F, z = (float) anchor[2] + .5F;
        x += NORMAL_X[direction] * .5625F; z += NORMAL_Z[direction] * .5625F;
        x += NORMAL_Z[direction] * offset(width); z -= NORMAL_X[direction] * offset(width); y += offset(height);
        return new double[] { x, y, z };
    }
}
