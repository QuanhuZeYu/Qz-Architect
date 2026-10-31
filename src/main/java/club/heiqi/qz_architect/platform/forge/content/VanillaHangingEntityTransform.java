package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.entity.item.EntityPainting;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/**
 * 原版悬挂实体经同一内容入口解释挂载姿态；同名 Tile 字段不代表模组采用此契约。
 * 水平镜像改变支撑位置、法向和展示物旋转；Painting 保留 Motive，原版没有镜像画面编码。
 */
public final class VanillaHangingEntityTransform {

    public interface Capability {

        double[] transform(ContentRecord record, NBTTagCompound tag, double[] local, SpatialTransform transform)
            throws IOException;
    }

    private static final int[] NORMAL_X = { 0, -1, 0, 1 }, NORMAL_Z = { 1, 0, -1, 0 },
        LEGACY_DIRECTION = { 2, 1, 0, 3 };

    private VanillaHangingEntityTransform() {}

    public static void install(ContentRegistry<Capability> registry) {
        registry.register(
            "ItemFrame",
            "qz:vanilla",
            null,
            (record, tag, local, transform) -> apply(record, tag, local, transform, false));
        registry.register(
            "Painting",
            "qz:vanilla",
            null,
            (record, tag, local, transform) -> apply(record, tag, local, transform, true));
    }

    private static double[] apply(ContentRecord record, NBTTagCompound tag, double[] local, SpatialTransform transform,
        boolean painting) throws IOException {
        String identity = painting ? "Painting" : "ItemFrame";
        requireSourceClass(record, "net.minecraft.entity.item.Entity" + identity);
        int direction = direction(tag);
        int[] dimensions = dimensions(tag, painting);
        long[] localTile = localTile(tag, local, direction, dimensions, identity);
        int[] orientation = orientation(transform, direction, identity);
        int targetDirection = orientation[0], handedness = orientation[1];
        long[] targetTile = transform.cell(localTile[0], localTile[1], localTile[2]);
        // setDirection 对 32/64 像素画幅沿水平方向额外偏移半格；镜像后换到相邻支撑锚点，保持整个画幅中心。
        if (offset(dimensions[0]) != 0 && handedness < 0) {
            targetTile[0] = Math.subtractExact(targetTile[0], NORMAL_Z[targetDirection]);
            targetTile[2] = Math.addExact(targetTile[2], NORMAL_X[targetDirection]);
        }
        double[] targetCenter = center(targetTile, targetDirection, dimensions[0], dimensions[1]),
            expected = transform.point(local[0], local[1], local[2]);
        for (int axis = 0; axis < 3; axis++)
            if (targetCenter[axis] != expected[axis]) throw new IOException("原版悬挂锚点不能表达目标位置：" + identity);
        writePose(tag, targetTile, targetDirection);
        if (!painting) rotateItem(tag, handedness);
        return targetCenter;
    }

    private static int[] dimensions(NBTTagCompound tag, boolean painting) {
        if (!painting) return new int[] { 9, 9 };
        EntityPainting.EnumArt art = EntityPainting.EnumArt.Kebab;
        for (EntityPainting.EnumArt candidate : EntityPainting.EnumArt.values())
            if (candidate.title.equals(tag.getString("Motive"))) {
                art = candidate;
                break;
            }
        return new int[] { art.sizeX, art.sizeY };
    }

    private static long[] localTile(NBTTagCompound tag, double[] local, int direction, int[] dimensions,
        String identity) throws IOException {
        if (!tag.hasKey("TileX", 3) || !tag.hasKey("TileY", 3) || !tag.hasKey("TileZ", 3))
            throw new IOException("原版悬挂实体缺少整数锚点：" + identity);
        long[] sourceTile = { tag.getInteger("TileX"), tag.getInteger("TileY"), tag.getInteger("TileZ") };
        double[] sourceCenter = center(sourceTile, direction, dimensions[0], dimensions[1]);
        NBTTagList source = tag.getTagList("Pos", 6);
        if (source.tagCount() != 3 || !Double.isFinite(source.func_150309_d(1))
            || source.func_150309_d(0) != sourceCenter[0]
            || source.func_150309_d(2) != sourceCenter[2]) throw new IOException("原版悬挂实体来源位置与锚点不符：" + identity);
        // Entity.writeToNBT 的 PosY 包含 ySize，EntityHanging.readEntityFromNBT 则按 Tile/Direction 重建实际中心。
        // X/Z 取原始 Pos，Y 按同版 setDirection 恢复实际点，与独立局部位置之差才是整数捕获原点。
        double[] actualSource = { source.func_150309_d(0), sourceCenter[1], source.func_150309_d(2) };
        long[] result = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            double origin = actualSource[axis] - local[axis];
            if (!Double.isFinite(origin) || origin != Math.rint(origin)
                || origin < Long.MIN_VALUE
                || origin > Long.MAX_VALUE) throw new IOException("原版悬挂实体捕获原点不是整数坐标：" + identity);
            result[axis] = Math.subtractExact(sourceTile[axis], (long) origin);
        }
        return result;
    }

    /** MC 1.7.10 仅能编码保持竖直向上的墙面挂载；其余轴变换作为明确能力缺口。 */
    private static int[] orientation(SpatialTransform transform, int direction, String identity) throws IOException {
        double[] normal = transform.direction(NORMAL_X[direction], 0, NORMAL_Z[direction]);
        if (normal[1] != 0) throw new IOException("原版悬挂实体只能安装在竖直墙面：" + identity);
        double[] up = transform.direction(0, 1, 0);
        if (up[0] != 0 || up[1] != 1 || up[2] != 0) throw new IOException("原版悬挂实体不能表达改变竖直向上的姿态：" + identity);
        int targetDirection = direction(normal);
        double[] tangent = transform.direction(NORMAL_Z[direction], 0, -NORMAL_X[direction]);
        int handedness = (int) (tangent[0] * NORMAL_Z[targetDirection] - tangent[2] * NORMAL_X[targetDirection]);
        return new int[] { targetDirection, handedness };
    }

    private static void writePose(NBTTagCompound tag, long[] tile, int direction) {
        tag.setInteger("TileX", Math.toIntExact(tile[0]));
        tag.setInteger("TileY", Math.toIntExact(tile[1]));
        tag.setInteger("TileZ", Math.toIntExact(tile[2]));
        tag.setByte("Direction", (byte) direction);
        tag.setByte("Dir", (byte) LEGACY_DIRECTION[direction]);
        NBTTagList rotation = new NBTTagList();
        rotation.appendTag(new NBTTagFloat(direction == 0 ? 180 : direction == 2 ? 0 : direction * 90));
        rotation.appendTag(new NBTTagFloat(0));
        tag.setTag("Rotation", rotation);
    }

    private static void rotateItem(NBTTagCompound tag, int handedness) throws IOException {
        if (!tag.hasKey("ItemRotation")) return;
        if (!tag.hasKey("ItemRotation", 99)) throw new IOException("原版展示框物品旋转类型无效");
        int itemRotation = tag.getByte("ItemRotation");
        if (itemRotation < 0 || itemRotation > 3) throw new IOException("原版展示框物品旋转超出四档范围");
        // RenderItemFrame 按 -90° * ItemRotation 绕墙面法向旋转；水平镜像反转该旋转的手性。
        tag.setByte("ItemRotation", (byte) Math.floorMod(handedness * itemRotation, 4));
    }

    private static void requireSourceClass(ContentRecord record, String expected) throws IOException {
        if (!record.contract.equals("forge:entity_source")) throw new IOException("原版悬挂实体缺少完整来源契约");
        SemanticValue source = record.value.propertyValues()
            .get("data");
        SemanticValue implementation = source == null || source.type != SemanticValue.Type.PROPERTIES ? null
            : source.propertyValues()
                .get("entity_class");
        if (implementation == null || implementation.type != SemanticValue.Type.TEXT
            || !expected.equals(implementation.text())) throw new IOException("原版悬挂实体来源实现不符：" + expected);
    }

    private static int direction(NBTTagCompound tag) throws IOException {
        if (tag.hasKey("Direction", 99)) {
            int value = tag.getByte("Direction");
            if (value >= 0 && value < 4) return value;
        } else if (tag.hasKey("Dir", 99)) {
            int value = tag.getByte("Dir");
            if (value >= 0 && value < 4) return LEGACY_DIRECTION[value];
        }
        throw new IOException("原版悬挂实体缺少可解释的水平方向");
    }

    private static int direction(double[] normal) throws IOException {
        for (int value = 0; value < 4; value++)
            if (normal[0] == NORMAL_X[value] && normal[2] == NORMAL_Z[value]) return value;
        throw new IOException("原版悬挂实体法向不是水平单轴");
    }

    private static float offset(int pixels) {
        return pixels == 32 || pixels == 64 ? 0.5F : 0;
    }

    private static double[] center(long[] tile, int direction, int width, int height) {
        // 保持 MC 1.7.10 EntityHanging.setDirection 的 float 运算顺序，避免将平台坐标精度伪装成可表达姿态。
        float x = (float) tile[0] + 0.5F, y = (float) tile[1] + 0.5F, z = (float) tile[2] + 0.5F;
        x += NORMAL_X[direction] * 0.5625F;
        z += NORMAL_Z[direction] * 0.5625F;
        x += NORMAL_Z[direction] * offset(width);
        z -= NORMAL_X[direction] * offset(width);
        y += offset(height);
        return new double[] { x, y, z };
    }
}
