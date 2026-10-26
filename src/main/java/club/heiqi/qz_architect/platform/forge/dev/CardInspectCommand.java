package club.heiqi.qz_architect.platform.forge.dev;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.util.ChatComponentText;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 每次重新打开磁盘文件；输出有界摘要，逐格资料留给明确的小范围查询。 */
public final class CardInspectCommand extends CommandBase {
    private final ServerRuntime runtime;
    public CardInspectCommand(ServerRuntime runtime) { this.runtime=runtime; }
    @Override public String getCommandName() { return "qz_card_dev"; }
    @Override public String getCommandUsage(ICommandSender sender) {
        return "/qz_card_dev inspect 蓝图UUID [x1 y1 z1 x2 y2 z2]";
    }
    @Override public int getRequiredPermissionLevel() { return 2; }
    @Override public void processCommand(ICommandSender sender, String[] args) {
        if (!club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled()) throw new net.minecraft.command.CommandException("请先在建筑师配置中开启 debug 探针");
        if ((args.length != 2 && args.length != 8) || !args[0].equals("inspect")) throw new WrongUsageException(getCommandUsage(sender));
        UUID id;
        try { id = UUID.fromString(args[1]); } catch (IllegalArgumentException e) { throw new CommandException("非法蓝图 UUID"); }
        Path file = runtime.library().file(id);
        // inspect 是开发检查入口，完整校验和读取移交后台，禁止在服务端 tick 扫描全文件。
        runtime.inspect(file, args, sender);
    }
    public static String inspect(Path file, String[] args) throws IOException {
        BlueprintIdentity identity = CardValidator.validate(file);
        try (PngCardReader card = new PngCardReader(file); BodyReader body = new BodyReader(card)) {
            long[] bounds = { 0, 0, 0, Math.min(7, body.sizeX() - 1), Math.min(7, body.sizeY() - 1), Math.min(7, body.sizeZ() - 1) };
            if (args.length == 8) {
                try { for (int i = 0; i < bounds.length; i++) bounds[i] = Long.parseLong(args[i + 2]); }
                catch (NumberFormatException e) { throw new IOException("非法查询坐标", e); }
            }
            StringBuilder text = new StringBuilder("蓝图 ").append(identity).append("，名称=").append(card.name())
                .append("，尺寸=").append(body.sizeX()).append(',').append(body.sizeY()).append(',').append(body.sizeZ())
                .append("，记录=").append(body.recordCount()).append("，页=").append(body.pageCount());
            long[] counts = new long[3];
            body.readCells(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5], (x,y,z,content) -> {
                counts[0] = Math.incrementExact(counts[0]);
                if (content.ref.partition.equals("qz:entry")) counts[1] = Math.incrementExact(counts[1]);
                else counts[2] = Math.incrementExact(counts[2]);
                if (counts[0] <= 16) text.append("\n(").append(x).append(',').append(y).append(',').append(z).append(") ")
                    .append(content.ref).append(' ').append(content.contract).append(' ').append(content.value);
            });
            text.append("\n查询格位=").append(counts[0]).append("，正式=").append(counts[1]).append("，来源=").append(counts[2]);
            return text.toString();
        } catch (IllegalArgumentException e) { throw new IOException("查询范围无效", e); }
    }
}
