package club.heiqi.qz_architect.platform.forge.dev;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentText;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Actor;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Entry;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.OperationKind;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Result;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Type;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Phase;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Scan;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Display;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService;

/** 仅开发配置下装配；命令消费真实领域结果，不写 raw 状态、不模拟扫描或材料系统。
 * 提交意图格式：translate:WORLD:x:y:z rotate:LOCAL:Y:1 mirror:WORLD:X move:x:y:z。 */
public final class InstanceDevCommand extends CommandBase {
    private final ForgeInstanceService service;
    public InstanceDevCommand(ForgeInstanceService service) { this.service=service; }
    @Override public String getCommandName() { return "qz_instance_dev"; }
    @Override public int getRequiredPermissionLevel() { return 2; }
    @Override public String getCommandUsage(ICommandSender sender) {
        return "/qz_instance_dev list | show UUID | create blueprintUUID SHA256 anchorX anchorY anchorZ SURVIVAL|CREATIVE"
            + " | cancel-create token | begin UUID revision ADJUSTMENT|DISPLAY | commit UUID operation revision intent..."
            + " | display UUID operation revision TERRAIN|PER_BLOCK opacity | abandon UUID operation"
            + " | scan UUID revision | cancel UUID revision [operation] | admin-delete UUID revision | check UUID | save";
    }
    @Override public void processCommand(ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) throw new WrongUsageException(getCommandUsage(sender));
        try {
            if (args[0].equals("list") && args.length == 1) {
                message(sender, service.status());
                message(sender, "目录版本=" + service.version());
                for (Entry entry : service.directory()) message(sender, entry.id + " revision=" + entry.revision);
                return;
            }
            if (args[0].equals("show") && args.length == 2) { detail(sender, service.detail(UUID.fromString(args[1]))); return; }
            if (args[0].equals("check") && args.length == 2) { service.refreshContent(UUID.fromString(args[1]), text -> message(sender, text)); return; }
            if (args[0].equals("save") && args.length == 1) { service.save(); message(sender, "当前事实已交后台保存；查询服务状态确认保存错误"); return; }
            if (!(sender instanceof EntityPlayerMP)) throw new CommandException("实例修改开发入口仅接受服务端玩家");
            EntityPlayerMP player=(EntityPlayerMP) sender; Actor actor=service.actor(player); Result result;
            switch (args[0]) {
                case "create":
                    count(args, 7, sender);
                    BlueprintIdentity content=new BlueprintIdentity(UUID.fromString(args[1]), hash(args[2]));
                    UUID token=service.create(actor, content, player.dimension, Long.parseLong(args[3]), Long.parseLong(args[4]), Long.parseLong(args[5]),
                        Type.valueOf(args[6]), reply -> { if (reply.error != null) message(sender, reply.error); else result(sender, reply.result); });
                    message(sender, "正式卡片校验已受理，创建token=" + token + "；结果未确认时查询目录，不自动重发创建"); return;
                case "cancel-create":
                    count(args, 2, sender); message(sender, service.cancelCreation(actor, UUID.fromString(args[1])) ? "创建意图已结束" : "创建意图已结束或不属于当前连接"); return;
                case "begin":
                    count(args, 4, sender); result=service.begin(UUID.fromString(args[1]), actor, Long.parseLong(args[2]), OperationKind.valueOf(args[3])); break;
                case "commit":
                    if (args.length < 5) throw new WrongUsageException(getCommandUsage(sender));
                    List<Adjustment> ordered=new ArrayList<>();
                    for (int n=4; n<args.length; n++) ordered.add(intention(args[n]));
                    result=service.commit(UUID.fromString(args[1]), actor, UUID.fromString(args[2]), Long.parseLong(args[3]), ordered); break;
                case "display":
                    count(args, 6, sender); result=service.display(UUID.fromString(args[1]), actor, UUID.fromString(args[2]), Long.parseLong(args[3]), Display.valueOf(args[4]), Float.parseFloat(args[5])); break;
                case "abandon":
                    count(args, 3, sender); result=service.abandon(UUID.fromString(args[1]), actor, UUID.fromString(args[2])); break;
                case "scan":
                    count(args, 3, sender); result=service.scan(UUID.fromString(args[1]), actor, Long.parseLong(args[2])); break;
                case "cancel":
                    if (args.length != 3 && args.length != 4) throw new WrongUsageException(getCommandUsage(sender));
                    result=service.cancel(UUID.fromString(args[1]), actor, args.length == 4 ? UUID.fromString(args[3]) : null, Long.parseLong(args[2]), false); break;
                case "admin-delete":
                    count(args, 3, sender); result=service.cancel(UUID.fromString(args[1]), actor, null, Long.parseLong(args[2]), true); break;
                default: throw new WrongUsageException(getCommandUsage(sender));
            }
            result(sender, result);
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException e) { throw new CommandException(e.getMessage() == null ? e.toString() : e.getMessage()); }
    }
    private void count(String[] args, int expected, ICommandSender sender) throws WrongUsageException {
        if (args.length != expected) throw new WrongUsageException(getCommandUsage(sender));
    }
    private static byte[] hash(String text) {
        if (text.length() != 64) throw new IllegalArgumentException("SHA-256须为64位十六进制");
        byte[] hash=new byte[32];
        for (int n=0; n<hash.length; n++) {
            int high=Character.digit(text.charAt(n*2), 16), low=Character.digit(text.charAt(n*2+1), 16);
            if (high < 0 || low < 0) throw new IllegalArgumentException("非法SHA-256"); hash[n]=(byte)((high << 4) | low);
        }
        return hash;
    }
    private static Adjustment intention(String text) {
        String[] p=text.split(":");
        if (p[0].equals("translate") && p.length == 5) return Adjustment.translate(Long.parseLong(p[2]), Long.parseLong(p[3]), Long.parseLong(p[4]), SpatialTransform.Frame.valueOf(p[1]));
        if (p[0].equals("rotate") && p.length == 4) return Adjustment.rotate(SpatialTransform.Axis.valueOf(p[2]), Integer.parseInt(p[3]), SpatialTransform.Frame.valueOf(p[1]));
        if (p[0].equals("mirror") && p.length == 3) return Adjustment.mirror(SpatialTransform.Axis.valueOf(p[2]), SpatialTransform.Frame.valueOf(p[1]));
        if (p[0].equals("move") && p.length == 4) return Adjustment.move(Long.parseLong(p[1]), Long.parseLong(p[2]), Long.parseLong(p[3]));
        throw new IllegalArgumentException("非法调整意图：" + text);
    }
    private static void message(ICommandSender sender, String text) { sender.addChatMessage(new ChatComponentText(text)); }
    private static void result(ICommandSender sender, Result result) { message(sender, result.code + "：" + result.message); if (result.detail != null) detail(sender, result.detail); }
    private static void detail(ICommandSender sender, Detail detail) {
        if (detail == null) { message(sender, "实例不存在"); return; }
        InstanceFacts f=detail.facts;
        message(sender, "实例=" + f.id + "，revision=" + f.revision + "，owner=" + f.owner + "，类型=" + f.type + "，维度=" + f.dimension);
        message(sender, "蓝图=" + f.content + "，尺寸=" + f.sizeX + "," + f.sizeY + "," + f.sizeZ);
        message(sender, "阶段=" + (f.phase == Phase.ADJUSTING ? "调整" : "内容/变换已永久固定")
            + "，扫描=" + (f.scan == Scan.NOT_REQUESTED ? "未请求" : f.scan == Scan.STOPPED ? "已停止，待手动扫描" : "实际需求扫描待接入"));
        message(sender, "锚点=" + f.transform.anchor(SpatialTransform.Axis.X) + "," + f.transform.anchor(SpatialTransform.Axis.Y) + "," + f.transform.anchor(SpatialTransform.Axis.Z)
            + "，轴映射=" + Arrays.toString(f.transform.basis()) + "，模式=" + f.display + "，透明度=" + f.opacity + "，内容错误=" + f.contentProblem);
        message(sender, detail.operation == null ? "操作空闲" : "操作者=" + detail.operation.player + "，operation=" + detail.operation.id + "，提交revision=" + detail.operation.revision + "，编辑=" + detail.operation.kind);
    }
}
