package club.heiqi.qz_architect.client;

import java.nio.file.Path;
import java.nio.file.Paths;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 开发命令通过 ClientRuntime 管理预览会话、展示条件与诊断。 */
public final class PreviewDevCommand extends CommandBase {

    private final ClientRuntime runtime;

    public PreviewDevCommand(ClientRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public String getCommandName() {
        return "qz_preview_dev";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/qz_preview_dev open 文件 | move ID x y z | rotate ID X|Y|Z quarter WORLD|LOCAL | mirror ID X|Y|Z WORLD|LOCAL | mode ID terrain|blocks | opacity ID 0..1 | close ID | inspect ID | distance 值 | budget 毫秒";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (!club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled())
            throw new net.minecraft.command.CommandException("请先在建筑师配置中开启 debug 探针");
        try {
            if (args.length == 0) throw new IllegalArgumentException(getCommandUsage(sender));
            if (args[0].equals("open")) {
                if (args.length != 2) throw new IllegalArgumentException("open 文件路径");
                Path file = Paths.get(args[1]);
                if (!file.isAbsolute()) file = runtime.imports.resolve(file);
                ClientRuntime.tell("已创建预览会话 " + runtime.open(file));
                return;
            }
            if (args[0].equals("distance")) {
                runtime.configureDistance(Double.parseDouble(args[1]));
                return;
            }
            if (args[0].equals("budget")) {
                runtime.configureBudget(Double.parseDouble(args[1]));
                return;
            }
            if (args.length < 2) throw new IllegalArgumentException(getCommandUsage(sender));
            int id = Integer.parseInt(args[1]);
            if (args[0].equals("close")) {
                runtime.close(id);
                return;
            }
            if (args[0].equals("inspect")) {
                ClientRuntime.tell(runtime.inspect(id));
                return;
            }
            PreviewSession s = runtime.session(id);
            switch (args[0]) {
                case "move":
                    if (s.transform == null) throw new IllegalArgumentException("文件尚未就绪");
                    s.transform = s.transform
                        .move(Long.parseLong(args[2]), Long.parseLong(args[3]), Long.parseLong(args[4]));
                    break;
                case "rotate":
                    if (s.transform == null) throw new IllegalArgumentException("文件尚未就绪");
                    s.transform = s.transform.rotate(
                        SpatialTransform.Axis.valueOf(args[2].toUpperCase(java.util.Locale.ROOT)),
                        Integer.parseInt(args[3]),
                        SpatialTransform.Frame.valueOf(args[4].toUpperCase(java.util.Locale.ROOT)));
                    break;
                case "mirror":
                    if (s.transform == null) throw new IllegalArgumentException("文件尚未就绪");
                    s.transform = s.transform.mirror(
                        SpatialTransform.Axis.valueOf(args[2].toUpperCase(java.util.Locale.ROOT)),
                        SpatialTransform.Frame.valueOf(args[3].toUpperCase(java.util.Locale.ROOT)));
                    break;
                case "mode":
                    s.mode = PreviewSession.Mode.valueOf(args[2].toUpperCase(java.util.Locale.ROOT));
                    s.invalidate();
                    break;
                case "opacity":
                    float alpha = Float.parseFloat(args[2]);
                    if (!Float.isFinite(alpha) || alpha < 0 || alpha > 1)
                        throw new IllegalArgumentException("透明度需在[0,1]");
                    s.opacity = alpha;
                    break;
                default:
                    throw new IllegalArgumentException(getCommandUsage(sender));
            }
        } catch (RuntimeException e) {
            ClientRuntime.tell("预览命令失败：" + (e.getMessage() == null ? getCommandUsage(sender) : e.getMessage()));
        }
    }
}
