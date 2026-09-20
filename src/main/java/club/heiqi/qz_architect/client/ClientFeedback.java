package club.heiqi.qz_architect.client;

import java.util.Arrays;

import net.minecraft.client.resources.I18n;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ChatComponentTranslation;

import club.heiqi.qz_architect.QzArchitect;

/**
 * 玩家反馈的出口：<b>展示与日志留痕同源</b>，并持有全仓唯一的 {@code I18n.format} 调用点 {@link #describe}。
 *
 * <p>2026-09-19 实机反馈暴露的缺口：创建蓝图被单元上限拒绝时，聊天栏有明确文案、日志里零命中——「玩家看到了
 * 什么」无法从日志复现，诊断只能靠口述。此后捕获与放置的玩家文案都经本类出口，每条都在日志里留痕。</p>
 *
 * <p><b>「唯一」的准确范围是「{@code I18n.format} 的调用点」，不是「玩家可见文本」</b>——第 83 路 F83-4
 * 用三处反例指出原写法过度声明。{@code describe} 是仓内唯一直接调本地化入口的地方——{@code I18n}、
 * 以及它包住的 {@code Locale} 与 {@code StringTranslate}（这三个都由 {@code I18nCallSiteTest} 扫 class
 * 字节钉住，可实测）；而仓内仍有<b>不经它</b>的玩家可见文本通道，
 * 各有归属，别把下面这份清单读成遗漏：</p>
 * <ul>
 *   <li><b>聊天栏</b>：{@link #chat} 把键与参数交给原版 {@code ChatComponentTranslation}，由原版在
 *       <b>渲染期</b>格式化；{@code describe} 在那条路上只负责日志留痕。</li>
 *   <li><b>物品 tooltip</b>：走 {@code StatCollector}，是原版的另一套本地化通道。</li>
 *   <li><b>客户端配置页的字面量兜底</b>：{@code QzArchitectConfigLocalization} 的主通道走本类，但语言键
 *       未命中时会把 {@code FieldSpec} 里的 label / helper <b>字面量</b>原样透传（配置层没有语言表通道）
 *       ——那部分是兜底文案，不经本类、也不留痕。</li>
 *   <li><b>服务端通知</b>（如 {@code ServerProjectionRegistry} 的回滚提示）：服务端 side，不经本类。</li>
 * </ul>
 * <p>另有一条更细的边界：「展示 + 留痕同源」这条承诺只覆盖 <b>聊天栏与 toast 两类反馈</b>——界面里
 * 直接 {@code Signal.create(describe(...))} 的那些静态文本不产生日志。</p>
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
     * 全仓<b>唯一的 {@code I18n.format} 调用点</b>：本地化 + 三类失败降级，<b>永不抛</b>。
     *
     * <p>「唯一」指调用点，<b>不指玩家可见文本</b>——聊天栏 / 物品 tooltip / 服务端通知各有其它通道，
     * 清单见类注释（第 83 路 F83-4）。
     *
     * <h3>为什么是 public</h3>
     * <p>调用方分布在 {@code client} 与 {@code client.screen} / {@code client.config} 三个包——本仓
     * UI 文本散在四个 Screen 类里，可见性卡在包内就等于把边界只画到 {@code client} 包。
     * 第 80/81/82 三路审查连续三次发现同一形状：<b>「边界」只画到当时改的那个类，画完还把局部结论
     * 外推成通用规则</b>。把出口开成全仓可见，是让「唯一调用点」这句话有事实基础，而不是靠注释自律——
     * 现在这条事实另有 {@code I18nCallSiteTest} 扫 class 字节钉住。</p>
     *
     * <h3>三类失败各降一级，绝不抛</h3>
     * <ol>
     *   <li><b>语言表不可用</b>（未加载 / 纯 JVM）：{@code I18n.format} 直接解引用 null 抛 NPE。本方法
     *       捕获后降级。这一条尤其重要：本方法跑在 FML 事件派发链上，而 1.7.10 的 {@code EventBus.post}
     *       是「记录后重新抛出」，一次 NPE 会打断<b>该 tick 的后续监听者</b>（第 79 路 F79-3 实测）。</li>
     *   <li><b>键未命中</b>：1.7.10 的 {@code Locale.translateKeyPrivate} 返回键本身，本方法据此判为
     *       「没译出来」并降级成「键 + 参数」（无参时只给键）。</li>
     *   <li><b>模板与实参不匹配</b>：{@code Locale.formatMessage} 会把
     *       {@code MissingFormatArgumentException} 吞成 {@code "Format error: " + 模板} 并当作正常文本返回
     *       ——第 81 路 F81-2 实测：玩家进预览后 HUD 显示的就是「Format error: 预览 %s x %s …」，没有日志、
     *       没有用例变红。本方法识别这个前缀，<b>留 WARN 并降级</b>：坏文案可以忍，静默不可以。
     *       <b>已知边界</b>（第 83 路 F83-8）：判据是「返回文本以该前缀开头」，所以一个<b>本身就以
     *       {@code "Format error: "} 开头</b>的模板会被误判、白降一级。当前 258 个键无此形态；做精确
     *       判据得拿到本地化模板原文，而 1.7.10 只把它藏在 {@code Locale.translateKeyPrivate}（private）
     *       之后，不值得为当前不可达的分支在生产格式化路径上引入反射。</li>
     * </ol>
     *
     * <p><b>为什么降级不抛比「显示原文」更重要</b>：这三类失败都发生在玩家已经做完操作的时刻，异常会让
     * 操作本身看起来失败（而它其实成功了）。</p>
     *
     * @return 永不为 null 的非空文本
     */
    public static String describe(String translationKey, Object... arguments) {
        try {
            String text = I18n.format(translationKey, arguments);
            if (text != null && !text.isEmpty() && !translationKey.equals(text)) {
                if (text.startsWith(FORMAT_ERROR_PREFIX)) {
                    // 模板与实参不匹配：Locale 把它吞成了坏文案。留痕后照样降级——
                    // 玩家看到的仍是可读的「键 + 参数」，而日志里留下了是哪一条键。
                    // 刻意不节流（第 83 路 F83-9 提出后仍保持）：坏模板是「不该发生」的状态，而它若真
                    // 落在每 tick 的派发链上，重复刷屏正好是它存在的证据；限频反而会让这类缺陷更难被看见。
                    QzArchitect.LOG.warn("[feedback] 语言模板与实参不匹配：{} :: {}", translationKey, text);
                    return degrade(translationKey, arguments);
                }
                return text;
            }
        } catch (RuntimeException | LinkageError localizationUnavailable) {
            // 落到下面的降级文案：留痕优先于可读性，且绝不因为本地化失败而丢掉这条现场。
        }
        return degrade(translationKey, arguments);
    }

    /** 1.7.10 {@code Locale.formatMessage} 吞掉格式化异常时给的正文前缀。 */
    private static final String FORMAT_ERROR_PREFIX = "Format error: ";

    /** 降级文案：保留语言键（可过滤）与参数（可定位现场）。 */
    private static String degrade(String translationKey, Object... arguments) {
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
