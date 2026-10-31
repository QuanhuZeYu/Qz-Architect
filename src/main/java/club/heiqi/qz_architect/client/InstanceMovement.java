package club.heiqi.qz_architect.client;

import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ui.InstanceMovementRules;
import club.heiqi.qz_architect.client.ui.ToolPanels;
import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;

/** 抓取持有本地预览覆盖；右键冻结坐标并单次提交，实例事实由服务器裁决。 */
final class InstanceMovement {

    private final ClientRuntime runtime;
    private Grab grab;

    InstanceMovement(ClientRuntime runtime) {
        this.runtime = runtime;
    }

    private static final class Grab {

        final UUID id;
        final SingleplayerSession session;
        final World world;
        final EntityPlayer player;
        final ItemStack tool;
        final int dimension, slot;
        final InstanceFacts original;
        double right, up, forward;
        double offsetX, offsetY, offsetZ;
        SpatialTransform preview;
        boolean waiting;

        Grab(UUID id, SingleplayerSession session, Minecraft mc, InstanceFacts facts) {
            this.id = id;
            this.session = session;
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = player.dimension;
            slot = player.inventory.currentItem;
            tool = player.getHeldItem();
            original = facts;
            preview = facts.transform;
        }
    }

    boolean active() {
        return grab != null;
    }

    boolean holds(UUID id) {
        return grab != null && grab.id.equals(id);
    }

    SpatialTransform transform(UUID id, SpatialTransform original) {
        return holds(id) ? grab.preview : original;
    }

    static boolean holdingTool() {
        EntityPlayer player = Minecraft.getMinecraft().thePlayer;
        return player != null && player.getHeldItem() != null
            && player.getHeldItem()
                .getItem() == ArchitectTools.INTERACT;
    }

    private InstanceFacts facts(Grab current) {
        for (InstanceFacts item : current.session.instances())
            if (item.id.equals(current.id) && item.dimension == current.dimension) return item;
        return null;
    }

    private boolean current(Grab value) {
        Minecraft mc = Minecraft.getMinecraft();
        return runtime.session() == value.session && value.session.active()
            && value.session.ready()
            && mc.theWorld == value.world
            && mc.thePlayer == value.player
            && value.player.dimension == value.dimension
            && mc.currentScreen == null
            && value.player.inventory.currentItem == value.slot
            && value.player.getHeldItem() == value.tool
            && holdingTool();
    }

    void begin(UUID id) {
        Minecraft mc = Minecraft.getMinecraft();
        SingleplayerSession session = runtime.session();
        if (!holdingTool() || session == null || !session.ready())
            throw new IllegalStateException(ToolText.text("position_tool_required"));
        InstanceFacts item = null;
        for (InstanceFacts fact : session.instances())
            if (fact.id.equals(id) && fact.dimension == mc.thePlayer.dimension) {
                item = fact;
                break;
            }
        if (InstanceMovementRules.locked(item, session))
            throw new IllegalStateException(ToolText.text("position_locked"));
        if (!item.contentAvailable()) throw new IllegalStateException(item.contentProblem);
        cancel();
        Grab next = new Grab(id, session, mc, item);
        Vec3 eye = next.player.getPosition(1);
        double[] basis = basis(next.player);
        double[] point = runtime.grabPoint(id, eye, next.player.getLook(1));
        if (point == null) point = new double[] { item.transform.anchor(Axis.X), item.transform.anchor(Axis.Y),
            item.transform.anchor(Axis.Z) };
        // 相机带动命中格，锚点保留相对偏移，使大实例围绕抓取点跟随视角。
        next.offsetX = item.transform.anchor(Axis.X) - point[0];
        next.offsetY = item.transform.anchor(Axis.Y) - point[1];
        next.offsetZ = item.transform.anchor(Axis.Z) - point[2];
        double dx = point[0] - eye.xCoord, dy = point[1] - eye.yCoord, dz = point[2] - eye.zCoord;
        next.right = dx * basis[0] + dy * basis[1] + dz * basis[2];
        next.up = dx * basis[3] + dy * basis[4] + dz * basis[5];
        next.forward = dx * basis[6] + dy * basis[7] + dz * basis[8];
        grab = next;
        ClientRuntime.tell(ToolText.text("position_grabbing"));
    }

    // 相机局部基底由 yaw 确定右轴，竖直视角也保持可逆；实例自身朝向保持不变。
    private static double[] basis(EntityPlayer player) {
        double yaw = Math.toRadians(player.rotationYaw), pitch = Math.toRadians(player.rotationPitch);
        double sy = Math.sin(yaw), cy = Math.cos(yaw), sp = Math.sin(pitch), cp = Math.cos(pitch);
        return new double[] { cy, 0, sy, -sy * sp, cp, cy * sp, -sy * cp, -sp, cy * cp };
    }

    void tick() {
        Grab value = grab;
        if (value == null) return;
        if (!current(value)) {
            cancel();
            return;
        }
        InstanceFacts item = facts(value);
        if (!value.waiting
            && (InstanceMovementRules.locked(item, value.session) || item.revision != value.original.revision)) {
            finish(value, ToolText.text("position_changed"));
            return;
        }
        if (!value.waiting) update(value);
    }

    private void update(Grab value) {
        Vec3 eye = value.player.getPosition(1);
        double[] b = basis(value.player);
        long x = Math.round(eye.xCoord + b[0] * value.right + b[3] * value.up + b[6] * value.forward + value.offsetX);
        long y = Math.round(eye.yCoord + b[1] * value.right + b[4] * value.up + b[7] * value.forward + value.offsetY);
        long z = Math.round(eye.zCoord + b[2] * value.right + b[5] * value.up + b[8] * value.forward + value.offsetZ);
        if (value.preview.anchor(Axis.X) != x || value.preview.anchor(Axis.Y) != y
            || value.preview.anchor(Axis.Z) != z) {
            value.preview = value.original.transform.move(x, y, z);
            runtime.previewTransform(value.id, value.preview);
        }
    }

    boolean scroll(int delta) {
        if (grab == null) return false;
        if (!current(grab)) {
            cancel();
            return false;
        }
        if (!grab.waiting) {
            grab.forward += Integer.signum(delta);
            update(grab);
        }
        return true;
    }

    boolean submit() {
        Grab value = grab;
        if (value == null) return false;
        if (!current(value)) {
            cancel();
            return true;
        }
        if (value.waiting) return true;
        InstanceFacts item = facts(value);
        if (InstanceMovementRules.locked(item, value.session) || item.revision != value.original.revision) {
            finish(value, ToolText.text("position_changed"));
            return true;
        }
        update(value);
        value.waiting = true;
        ClientRuntime.tell(ToolText.text("position_saving"));
        try {
            value.session.transform(value.id, value.original.revision, value.preview, result -> runtime.post(() -> {
                if (grab != value) return;
                if (!current(value)) {
                    cancel();
                    return;
                }
                finish(value, result.success() ? ToolText.text("position_saved") : result.error);
            }));
        } catch (IllegalArgumentException | IllegalStateException error) {
            finish(value, error.getMessage());
        }
        return true;
    }

    private void finish(Grab value, String message) {
        if (grab != value) return;
        cancel();
        ClientRuntime.tell(message);
        ToolPanels.openInstance(runtime, value.id, message);
    }

    void cancel() {
        Grab value = grab;
        if (value == null) return;
        grab = null;
        InstanceFacts item = facts(value);
        runtime.previewTransform(value.id, item == null ? value.original.transform : item.transform);
    }
}
