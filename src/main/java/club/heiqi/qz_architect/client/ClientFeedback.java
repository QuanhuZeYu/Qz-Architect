package club.heiqi.qz_architect.client;

import java.util.Arrays;

import net.minecraft.client.resources.I18n;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ChatComponentTranslation;

import club.heiqi.qz_architect.QzArchitect;

/**
 * 玩家可见反馈的唯一出口：<b>展示与日志留痕同源</b>。
 *
 * <p>2026-09-19 实机反馈暴露的缺口：创建蓝图被单元上限拒绝时，聊天栏有明确文案、日志里零命中——「玩家看到了
 * 什么」无法从日志复现，诊断只能靠口述。此后捕获与放置的玩家文案都经本类出口，每条都在日志里留痕。</p>
 *
 * <p>级别约定：拒绝 / 失败（玩家以为成功但其实没做）用 {@code failure=true} 落 WARN；状态推进落 INFO。
 * 日志行格式 {@code [feedback] <语言键> :: <本地化后文本>}，既可按语言键过滤，也能直接读懂。</p>
 *
 * <p><b>覆盖范围</b>：聊天栏，以及界面 toast（toast 不经过聊天栏，由调用方经 {@link #logOnly} 显式留痕）。
 * <b>不覆盖</b>（登记边界，各有归属）：HUD 常驻状态行（{@code CaptureStatusHud} 的持续读数——逐条留痕会把日志
 * 刷成流水账）、界面内联的错误文案、{@code /qz_architect} 指令回执（服务端 side）。第 73 路 R73-I2 据此把
 * 「唯一出口」的口径收窄到「聊天栏 + toast 两类玩家反馈」，避免自述与覆盖面不符。</p>
 *
 * <p>调用约束：只在客户端主线程调用（聊天组件与 {@code I18n} 都非线程安全）。本地化不可用时降级为
 * 「语言键 + 参数」，绝不让日志本身抛异常而掩盖现场。</p>
 */
public final class ClientFeedback {

    private ClientFeedback() {}

    /** 状态推进类反馈（成功 / 提示）：聊天栏 + INFO 日志。 */
    public static void info(EntityPlayer player, String translationKey, Object... arguments) {
        chat(player, false, translationKey, arguments);
    }

    /** 只落日志、不发聊天：界面在屏时反馈走 toast，但留痕不能因此丢失。 */
    public static void logOnly(boolean failure, String translationKey, Object... arguments) {
        write(failure, translationKey, arguments);
    }

    /** 聊天栏 + 日志；{@code failure} 决定日志级别。 */
    public static void chat(EntityPlayer player, boolean failure, String translationKey, Object... arguments) {
        write(failure, translationKey, arguments);
        if (player == null) {
            return;
        }
        try {
            player.addChatComponentMessage(new ChatComponentTranslation(translationKey, arguments));
        } catch (RuntimeException | LinkageError chatFailure) {
            QzArchitect.LOG.warn("Could not show player feedback: " + translationKey, chatFailure);
        }
    }

    /**
     * 本地化后的文案；本地化不可用（语言表未加载 / 纯 JVM）时降级为「语言键 + 参数」。
     *
     * <p><b>可见性是公开的</b>：这是全仓「本地化失败不抛异常」的唯一出口。任何在事件派发链上跑的
     * 格式化（tick 监听、网络回调）都必须经它，否则语言表一坏就会把异常抛进 {@code EventBus.post}
     * ——1.7.10 的 post 是「记录后重新抛出」，会打断该 tick 的后续监听者（第 79 路 F79-3 实测）。</p>
     *
     * @return 永不为 null 的非空文本
     */
    public static String describe(String translationKey, Object... arguments) {
        try {
            String text = I18n.format(translationKey, arguments);
            if (text != null && !text.isEmpty() && !translationKey.equals(text)) {
                return text;
            }
        } catch (RuntimeException | LinkageError localizationUnavailable) {
            // 落到下面的降级文案：留痕优先于可读性，且绝不因为本地化失败而丢掉这条现场。
        }
        return translationKey + " " + Arrays.toString(arguments);
    }

    private static void write(boolean failure, String translationKey, Object[] arguments) {
        String text = describe(translationKey, arguments);
        if (failure) {
            QzArchitect.LOG.warn("[feedback] {} :: {}", translationKey, text);
        } else {
            QzArchitect.LOG.info("[feedback] {} :: {}", translationKey, text);
        }
    }
}
