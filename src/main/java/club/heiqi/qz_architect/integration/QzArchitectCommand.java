package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.integration.ServerConfigMutationService.Result;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;

/**
 * 运维服务端解码限额的 {@code /qz_architect config} 根命令。
 *
 * <p>权限门槛只用原版 {@link #getRequiredPermissionLevel()} == 4：OP 玩家（ops 条目等级 ≥ 4）、
 * 服务端控制台与 RCON 可执行，非 OP 玩家不可执行，不做额外的单人 host 判断。</p>
 */
public final class QzArchitectCommand extends CommandBase {

    private static final String USAGE =
        "/qz_architect config list [prefix]|get <path>|set <path> <value>|reload";

    private final ServerConfigMutationService mutationService;

    /** @param mutationService 白名单事务修改服务 */
    public QzArchitectCommand(ServerConfigMutationService mutationService) {
        if (mutationService == null) {
            throw new IllegalArgumentException("mutationService must not be null");
        }
        this.mutationService = mutationService;
    }

    @Override
    public String getCommandName() {
        return "qz_architect";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return USAGE;
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 4;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        Result result = route(args);
        for (String line : result.lines()) {
            sender.addChatMessage(new ChatComponentText(line));
        }
    }

    private Result route(String[] args) {
        if (args == null || args.length < 2 || !"config".equals(args[0])) {
            return usageFailure();
        }
        String operation = args[1];
        if ("list".equals(operation) && args.length <= 3) {
            return mutationService.list(args.length == 3 ? args[2] : "");
        }
        if ("get".equals(operation) && args.length == 3) {
            return mutationService.get(args[2]);
        }
        if ("set".equals(operation) && args.length >= 4) {
            return mutationService.set(args[2], join(args, 3));
        }
        if ("reload".equals(operation) && args.length == 2) {
            return mutationService.reload();
        }
        return usageFailure();
    }

    private Result usageFailure() {
        return ServerConfigMutationService.Result.commandFailure("用法：" + USAGE);
    }

    private static String join(String[] values, int start) {
        StringBuilder joined = new StringBuilder();
        for (int i = start; i < values.length; i++) {
            if (joined.length() > 0) {
                joined.append(' ');
            }
            joined.append(values[i]);
        }
        return joined.toString();
    }
}
