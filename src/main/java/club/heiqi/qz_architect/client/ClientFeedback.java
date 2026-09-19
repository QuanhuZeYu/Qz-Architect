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
     * <p><b>契约是「永不抛」</b>：返回永不为 null 的非空文本。任何<b>在事件派发链上跑</b>的格式化都必须
     * 经它——语言表一坏，{@code I18n.format} 就直接解引用 null，而 1.7.10 的 {@code EventBus.post} 是
     * 「记录后重新抛出」，异常会打断该 tick 的后续监听者（第 79 路 F79-3 实测 NPE 逃出 tick 派发）。</p>
     *
     * <p><b>它不是全仓唯一出口</b>（如实声明）：仓内仍有大量构造期 / 渲染期 / 服务端的
     * {@code I18n.format} 直用点，那些不在派发链上，格式化失败只影响自己那一处。本条契约的适用范围就是
     * <b>派发链</b>。第 80/81 两路实测把「只改一个类、注释却写成通用规则」这件事踩了两次：捕获控制器
     * 链上原有 5 处（`corner1` / `preview` / `saving` / `downloading` / 经 {@code keyName()} 的
     * `key_unbound`；另有一处在完成回调链上）、放置控制器链上另有 3 处（`world_mode.layer` 每 tick 一次、
     * 两处 toast 文案）——都已在批次 80-处置 / 81-处置里改走本方法。</p>
     *
     * <p><b>与 {@code I18n.format} 的两处不等价</b>（如实声明，供调用方判断）：
     * ① 语言表未加载时前者抛 NPE、本方法降级；
     * ② 语言表已加载但<b>键未命中</b>时，1.7.10 的 {@code Locale.translateKeyPrivate} 返回键本身，
     * 本方法据此判为「没译出来」并降级成「键 + 参数」——无参调用因此会多出一个 {@code []} 尾巴
     * （第 81 路 F81-5 实测）。屏上多一个 {@code []} 优于整行变成 NPE。
     * 无参调用点的尾巴已在 {@link #describe} 内消除（参数为空时不追加 {@code []}）。</p>
     *
     * @return 永不为 null 的非空文本
     */
    static String describe(String translationKey, Object... arguments) {
        try {
            String text = I18n.format(translationKey, arguments);
            if (text != null && !text.isEmpty() && !translationKey.equals(text)) {
                return text;
            }
        } catch (RuntimeException | LinkageError localizationUnavailable) {
            // 落到下面的降级文案：留痕优先于可读性，且绝不因为本地化失败而丢掉这条现场。
        }
        if (arguments == null || arguments.length == 0) {
            // 无参调用不该多出一个 "[]" 尾巴：那既不是参数、也不是可读的现场
            return translationKey;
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
