package club.heiqi.qz_architect.platform.forge.dev;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.UUID;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/** 开发捕获与预算诊断命令；执行需操作员权限并开启 debug 探针。 */
public final class CaptureDevCommand extends CommandBase {

    private final ServerRuntime runtime;

    public CaptureDevCommand(ServerRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public String getCommandName() {
        return "qz_capture_dev";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/qz_capture_dev capture x1 y1 z1 x2 y2 z2 [名称] | status UUID | cancel UUID | budget bytes delayMs";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (!club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled())
            throw new net.minecraft.command.CommandException("请先在建筑师配置中开启 debug 探针");
        if (args.length == 0) throw new WrongUsageException(getCommandUsage(sender));
        if (args[0].equals("budget") && args.length == 3) {
            try {
                runtime.configureCapture(Long.parseLong(args[1]), Integer.parseInt(args[2]));
            } catch (IllegalArgumentException e) {
                throw new CommandException(e.getMessage());
            }
            sender.addChatMessage(new ChatComponentText(runtime.captureConfiguration()));
        } else if (args[0].equals("capture")) {
            if (args.length < 7) throw new WrongUsageException(getCommandUsage(sender));
            EntityPlayerMP player = getCommandSenderAsPlayer(sender);
            WorldServer world = (WorldServer) player.worldObj;
            long x1 = parseIntBounded(sender, args[1], -29999999, 29999999);
            long y1 = parseIntBounded(sender, args[2], 0, world.getHeight() - 1);
            long z1 = parseIntBounded(sender, args[3], -29999999, 29999999);
            long x2 = parseIntBounded(sender, args[4], -29999999, 29999999);
            long y2 = parseIntBounded(sender, args[5], 0, world.getHeight() - 1);
            long z2 = parseIntBounded(sender, args[6], -29999999, 29999999);
            StringBuilder name = new StringBuilder();
            for (int i = 7; i < args.length; i++) {
                if (name.length() != 0) name.append(' ');
                name.append(args[i]);
            }
            String fixedName = name.toString()
                .trim();
            if (fixedName.isEmpty()) fixedName = new SimpleDateFormat("yyyy-MM-dd-HH-mm").format(new Date());
            if (fixedName.length() > 4096) throw new CommandException("名称过长");
            CaptureRequest request = new CaptureRequest(
                player.getUniqueID(),
                "dimension:" + world.provider.dimensionId,
                fixedName,
                x1,
                y1,
                z1,
                x2,
                y2,
                z2);
            try {
                runtime.capture(world, request);
            } catch (IOException e) {
                ServerRuntime.LOG.error("捕获入口失败", e);
                throw new CommandException(e.getMessage());
            }
            sender.addChatMessage(new ChatComponentText("已接管捕获：" + request.id));
        } else if ((args[0].equals("status") || args[0].equals("cancel")) && args.length == 2) {
            UUID id;
            try {
                id = UUID.fromString(args[1]);
            } catch (IllegalArgumentException e) {
                throw new CommandException("非法作业 UUID");
            }
            CaptureJob job = runtime.job(id);
            if (job == null) throw new CommandException("作业不存在");
            if (args[0].equals("cancel")) job.cancel();
            sender.addChatMessage(new ChatComponentText("作业 " + id + "：" + job.status()));
        } else throw new WrongUsageException(getCommandUsage(sender));
    }
}
