package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.BuildActionCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SegmentPlanState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 每个投影各自的运行观测状态：谁在跑、跑到哪、是不是已经结束。
 *
 * <p><b>为什么状态归投影、不归"当前目标"</b>：同一份投影会被连续填充、移除、移动多次，玩家还会在投影之间
 * 来回切换查看。状态若只留一份给当前目标，切走再切回就只能从缓存视图重建身份——那是拿一份可能过期的
 * 观测去复活一次已经结束的运行。状态归投影之后，切换目标就只是换看谁。</p>
 *
 * <p><b>三个独立的水位，不能互相顶替</b>：</p>
 * <ul>
 *   <li><b>运行水位</b>（{@code epoch} + 已见最大 {@code attempt}）：回答"这是不是当前这次运行"。
 *       低 attempt 永不覆盖高 attempt，同一次运行一旦终态不得复活。</li>
 *   <li><b>观测修订号</b>（{@code revision}）：回答"这条读数是不是比我知道的更新"。可靠视图与可丢的
 *       realtime 帧<b>共用同一水位</b>，因此两条通道的到达顺序不再重要——先到的可靠读数不会被后到的
 *       旧帧退回，反过来也一样。相位枚举本身不是全序（回滚相位与各阶段计数不能比大小），所以必须有它。</li>
 *   <li><b>realtime 信封序号</b>（{@code sequence}）：回答"这条可丢帧是不是迟到的重放/乱序"。
 *       它只约束 realtime 通道自身，与修订号各管一段。</li>
 * </ul>
 *
 * <p><b>epoch 只由可靠通道建立</b>：进程世代一变，跨世代的序号水位就没有可比性。所以 realtime 帧
 * 必须匹配一个已经由视图或回执建立起来的 epoch，自己不能凭空建立世代；建立之后旧世代的帧一律拒收，
 * 且换代会在该投影上重置序号水位——否则新世代从 0 重新编号的帧会被旧世代的高水位挡住。
 * <b>边界假设</b>：换代由连接层（重连、换世界时的 {@code clear()}）保证被观察到；本类只在可靠通道上
 * 接受换代，不试图从任意一帧反推"这是不是新一代"。</p>
 *
 * <p><b>存在性屏障：清单只能清掉"比已知事实更旧"的东西</b>。清单说某份投影"不在途"，
 * 只有在<b>这份清单本身比该投影已知的生命周期事实更新</b>时才能采信。判据是同源的观测序号：
 * 受理与终态回执带服务端序号，带身份的可靠读数也带序号，清单带自己的序号，
 * 四者共用 {@code ObservationClock} 的同一个水位。没有这条屏障时，一份"在受理之前生成、
 * 却比上一个清单新"的迟到清单会把刚受理的运行当作"不在途"清掉（它的序号确实更大，但它比
 * <b>受理</b>旧）。<b>已见最大 attempt 只增不减</b>是同一件事的另一半：清单可以清"当前活动身份"，
 * 但不能把"本世代已经见过哪次运行"一起清掉，否则旧运行的终态帧又能生效。</p>
 *
 * <p><b>会话世代窗口（已知边界，本批不根治）</b>：世代由可靠通道建立，但连接层目前不提供会话代号，
 * 已排队进主线程的业务回调也不会因断连作废。因此"上一个连接的大序号"在新连接里仍然显得更新，
 * 可能把新世代的清单水位封住。<b>真正的隔离需要连接层给回调绑定会话 generation</b>；
 * 本类只在可靠通道上接受换代，并如实登记这个窗口，不假装它已经被解决。</p>
 *
 * <p><b>这里只做判定，不产生读数</b>：服务端是唯一真源（可靠视图 + 可靠回执 + 可丢进度帧），
 * 客户端不自行推断相位或计数。可丢通道的帧<b>可能早到而被丢弃</b>——这不影响正确性，
 * 可靠视图随后到达时会把读数恢复；不要反过来假设"realtime 一定晚于视图"。</p>
 */
public final class ProjectionProgressState {

    public static final long STALE_NANOS = 5_000_000_000L;

    /** 观察目标；0 表示没有目标。 */
    private long target;
    /**
     * 已采纳清单的观测修订号；-1 ＝ 还没收到过清单。
     *
     * <p><b>交付出去的档位不取自原始清单</b>：档位是运行事实的一部分，记在 {@link Track#state} 上，
     * 只由"被采纳"的行改写。原始清单只参与逐项采纳与名单比对。</p>
     */
    private long viewRevision = -1L;
    // 实例内只保留当前有效清单，跳过无事件帧的排序、容器分配与行组合；forget/clear 同步释放。
    // 供料回执和实时读数也会改变组合行，失效不能只依赖服务端 viewRevision。
    // 目标、本地请求 pending 与发送错误不参与清单，这些更新不使缓存失效。
    private View cachedView;
    private final Map<Long, Track> tracks = new HashMap<Long, Track>();
    /**
     * 会话墓碑：投影被清单判定"已删除"时的 {@link #viewRevision}。
     *
     * <p><b>它挡什么</b>：只挡"<b>在删除之前产生、删除之后才到</b>"的回执——判据是<b>回执自己的
     * 观测序号</b>不大于墓碑（见 {@code receipt}）。序号比墓碑新的回执说明它产生于删除之后，
     * 那不是迟到而是这次删除的后继事实，必须放行（成功的 CANCEL 正是"先广播删除清单、紧接着发终态回执"）。</p>
     *
     * <p><b>回收</b>：墓碑只在"删除它的那份清单仍是当前清单"期间有意义。{@code updateView} 采纳一份更新的
     * 清单时会连同回收它们——保留长度上界 = 最近一次清单删除掉的 id 数，与会话内删除总数无关
     * （只判失效而不回收会让这张表随删除历史无界增长）。</p>
     *
     * <p><b>但回收不等于"墓碑从此拦不下任何东西"</b>：回收之后，一份"删除之前产生、删除之后才到"的旧受理
     * 又能重建 track，旧终态也能再次作为反馈事实被采纳。换句话说这是一次<b>主动结束的历史保护窗口</b>，
     * 不是"逻辑上不可能再到"。{@code forget} 是另一种窗口结束条件（服务端明确回答该 id 不存在）。</p>
     *
     * <p><b>已知边界</b>：删除之后的下一份清单到达时墓碑即被回收，此后"删除前产生的旧受理"又能重建
     * track。这条窗口由"清单水位前进不证明该 id 重新存在"决定，本批不声称已关闭；触发它的迟到回执
     * 在真实链路上未被注入验证。</p>
     */
    private final Map<Long, Long> tombstones = new HashMap<Long, Long>();

    /**
     * 选择观察目标。
     *
     * <p><b>只换看谁，不重建事实</b>：每个投影的运行状态本来就各自保存，因此切走再切回看到的是它自己的
     * 状态，而不是从一份缓存视图里重新推断出来的身份——后者正是"切走再切回复活已终态运行"的来源。</p>
     */
    public void select(long id) {
        target = id;
    }

    /**
     * 可靠视图到达（S2C 观测域，权威）。
     *
     * <p><b>旧清单整份丢弃</b>：清单带观测修订号，只有更新的清单才被采纳。没有这条判据时，一份迟到的
     * 旧清单会被读成"这些投影已经不在了"——它会把正在运行的投影从表里删掉，随后旧运行的身份又能重新
     * 绑上。用"看不见"推断"从未见过"是错的：看不见只说明这份清单旧。</p>
     *
     * <p>采纳之后，每一项都走<b>同一个采纳入口</b>：</p>
     * <ul>
     *   <li>带活动运行快照 ⇒ 采纳身份，并把这份快照当作一次读数参与修订号竞争：可靠查询因此能恢复面板，
     *       而不是只能干等 realtime 帧（realtime 是可丢的，查询才是可靠通道）；</li>
     *   <li>带终态载荷 ⇒ 采纳身份并标记终态，终态原因与首失败从此可查；</li>
     *   <li>两者都没有 ⇒ 这条投影当前没有运行信息，<b>不改变</b>已知事实，更不能用旧身份顶上。</li>
     * </ul>
     */
    public boolean updateView(View next) {
        if (next == null) {
            return false;
        }
        if (next.getRevision() <= viewRevision) {
            // 旧清单：不得清活动显示、不得删运行状态。它"没看见"某份投影，只说明它旧
            return false;
        }
        cachedView = null;
        viewRevision = next.getRevision();
        long now = System.nanoTime();
        for (ProjectionReadout row : next.getProjections()) {
            Track track = trackOf(row.getId());
            RunSnapshot run = row.getRun();
            RunOutcome outcome = row.getOutcome();
            // **先建立/清理本行运行所属的 epoch，再在该 epoch 上裁决存在性**（本轮 astra 阻断 E1）。
            // presentRevision 是**世代内**的水位：换代时 reset 把它归零，正是因为上一世代的序号在新世代
            // 没有可比性。若顺序反过来（先比较、后换代），本行的正事实会先被上一世代的负水位拒绝，
            // 紧接着 reset 又把刚写下的水位擦掉——于是可靠通道已经接受的新世代运行，在
            // exists / effectiveView 里缺席，要等第二份清单才能补回来。
            // 这里取的身份与下面分支真正交给 adoptRun 的那个身份**同源**；纯观测缺口（没有身份）不建立世代。
            // **边界**：这是"保留 Track 时可靠 API 已接受换代之后"的局部顺序问题，不声称连接层 clear 之后的
            // 正常换世界路径会复现；也不改变"epoch 只由可靠通道建立、可靠通道有序"的既有假设。
            RunIdentity reliable = outcome != null ? outcome.getIdentity()
                : !isInFlight(row.getState()) ? null
                : run != null ? run.getIdentity() : row.getIdentity();
            if (reliable != null) {
                adoptEpoch(track, reliable);
            }
            updateSupplies(track, row, next.getRevision(), now);
            // **出现在被采纳的清单里 ⇒ 这份投影存在**：present 只有"清单列过它"这一个正向来源。
            // 但"存在"与"不存在"是同一件事的两面，必须**共用一个水位**才能互相排序——无条件置真会让一份
            // 较旧、却恰好较新的含项清单把已经成立的"成功 CANCEL ⇒ 它不在了"翻转回来（本轮 astra 阻断 D2）。
            // 因此这里与 finish 的负事实一样按 Track.presentRevision 比较：只有更新的事实能改写 present。
            adoptPresence(track, true, next.getRevision());
            if (outcome != null) {
                RunIdentity id = outcome.getIdentity();
                if (adoptRun(track, id)) {
                    finish(track, outcome, next.getRevision());
                    adoptReadout(track, row, next.getRevision());
                    track.presenceRevision = Math.max(track.presenceRevision, next.getRevision());
                } else if (isCurrentRun(track, id)) {
                    // **已经终态的同一次运行**：不再重复 finish，但一份更新的清单仍可校正档位与读数行。
                    // "不必再迁移"与"不该再更新档位"是两件事——绑在同一个返回值上会让这次运行永远停在
                    // 旧档位，requested 也就再不登记（本轮 astra 建议 S1）。
                    adoptReadout(track, row, next.getRevision());
                }
                // 更旧的运行：整行都不采信，既不 finish 也不改档位（否则旧终态会与保住的当前运行并列）
                continue;
            }
            if (isInFlight(row.getState())) {
                if (run != null) {
                    if (adoptRun(track, run.getIdentity())) {
                        adoptReadout(track, row, next.getRevision());
                        adoptReading(track, run, now);
                    }
                } else if (row.getIdentity() != null) {
                    // 读数读不出来但身份在：仍然采纳身份，保留已有读数。
                    // 这正是"身份不依赖快照读取成功"——一次读数失败不该让这次运行从客户端消失
                    if (adoptRun(track, row.getIdentity())) {
                        adoptReadout(track, row, next.getRevision());
                        track.presenceRevision = Math.max(track.presenceRevision, next.getRevision());
                    }
                }
                // 连身份都没有：这是观测缺口，不是"运行换了"，保留已知事实而不是清空
                continue;
            }
            // 档位已经离开在途。但**只有比该投影已知的生命周期事实更新的清单**才有资格这么说：
            // 一份"在受理之前生成、却比上一个清单新"的迟到清单会在这里把刚受理的运行抹掉
            if (next.getRevision() <= track.presenceRevision) {
                // **未被采纳：整行都不得改写**（档位、读数行、活动状态）。档位是运行事实的一部分：
                // 让它被这份清单改成"不在途"，当前运行的后续 realtime 帧就会在 operationMatchesState
                // 处被拒——屏障保住了 Track，却没保住消费侧（本轮 astra 阻断 B3）。
                // 注意 present 仍在上面置真：清单列了它，"它存在"这一点可以采信。
                continue;
            }
            adoptReadout(track, row, next.getRevision());
            clearActivity(track);
        }
        // 清单是投影的权威名单：已经不在名单里的投影，其运行状态一并丢弃（否则会随会话无界增长）。
        // 同样只在更新的清单上做
        Iterator<Map.Entry<Long, Track>> entries = tracks.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Long, Track> entry = entries.next();
            long removedId = entry.getKey().longValue();
            if (!containsProjection(next, removedId)) {
                // 同样：清单必须比该投影已知的运行事实更新，才有资格说"它已经被删除"
                if (next.getRevision() <= latestPresence(entry.getValue())) {
                    continue;
                }
                entries.remove();
                // 墓碑：挡"删除之前产生、删除之后才到"的回执（判据是回执自己的序号，见 receipt）
                tombstones.put(Long.valueOf(removedId), Long.valueOf(next.getRevision()));
            }
        }
        // **墓碑回收**：墓碑只在"删除它的那份清单仍是当前清单"期间有意义，因此采纳更新的清单之后
        // 与失效同步真正移除；只判失效不回收，这张表会随会话内的删除历史无界增长（本轮 astra 阻断 B1）。
        //
        // <b>回收换来的是一个明确保留的窗口，不是"墓碑从此拦不下东西"</b>：被回收之后，"删除之前
        // 产生、删除之后才到"的旧受理又能重建 track，旧终态也能再次作为反馈事实被采纳（本轮 astra
        // 建议 S2）。是否会发生取决于真实链路上该回执能否晚于删除清单到达——本批只登记这个边界，
        // 不声称已经关闭它，也不声称它不会发生。
        if (!tombstones.isEmpty()) {
            Iterator<Map.Entry<Long, Long>> expired = tombstones.entrySet().iterator();
            while (expired.hasNext()) {
                if (expired.next().getValue().longValue() < next.getRevision()) {
                    expired.remove();
                }
            }
        }
        return true;
    }

    /** 三种请求各自登记，不把 NORMAL 等待预算误当成整个投影被占用。 */
    public void requested(long id, Operation operation, SupplyMode mode, long requestId) {
        if (target != id || operation != Operation.FILL && isInFlight(stateOf(id))) { return; }
        Track projection = trackOf(id);
        Track track = operation == Operation.FILL ? supplyTrack(projection, mode) : projection;
        track.requestId = requestId;
        track.requestPending = true;
        track.localFailureKey = null;
    }

    /** 无身份的拒绝只回答对应请求，不能清掉同意图的新请求。 */
    public boolean isCurrentRequest(Receipt receipt) {
        Track projection = tracks.get(Long.valueOf(receipt.getProjectionId()));
        if (projection == null) { return false; }
        Track track = receipt.getOperation() == Operation.FILL
            ? projection.supplies.get(receipt.getSupplyMode()) : projection;
        return track != null && track.requestId == receipt.getRequestId();
    }

    public boolean isSupplyRequestPending(SupplyMode mode) {
        Track projection = tracks.get(Long.valueOf(target));
        Track track = projection == null ? null : projection.supplies.get(mode);
        return track != null && track.requestPending;
    }

    public Receipt supplyReceipt(SupplyMode mode) {
        Track projection = tracks.get(Long.valueOf(target));
        Track track = projection == null ? null : projection.supplies.get(mode);
        return track == null ? null : track.lastReceipt;
    }

    public SupplySnapshot supply(SupplyMode mode) {
        Track projection = tracks.get(Long.valueOf(target));
        Track track = projection == null ? null : projection.supplies.get(mode);
        return supplySnapshot(mode, track);
    }

    /**
     * 回执到达。
     *
     * <p><b>三种回执的处置刻意不同</b>：</p>
     * <ul>
     *   <li><b>受理帧</b>（有身份、非终态）：采纳这次运行——采纳入口会同时作废旧读数与旧终态；</li>
     *   <li><b>终态帧</b>（带 outcome）：这次运行结束了；但<b>只有当它确实是当前或更新的运行时</b>
     *       才允许终结——旧运行的终态帧不能杀死新运行；</li>
     *   <li><b>拒绝帧</b>（既无身份也无终态）：<b>什么都不动</b>。它回答的是"你这次请求没被接下"，
     *       不是"正在跑的那次运行结束了"；照旧实现那样据此终结当前作业，一次被拒的重复请求
     *       就会让面板上的进度凭空消失。它<b>也不建运行状态</b>：为一次没被接下的请求建档，
     *       等于让任意 id 都能撑大这张表。</li>
     * </ul>
     *
     * @return 这条回执是否被采纳为<b>当前运行的运行事实</b>。false 有两种含义，调用方要分开看：
     *         "这是一条请求级结论（拒绝）"，或"它属于一次更旧/已结束的运行"。后者<b>不该</b>拿去更新
     *         当前运行的反馈与失败原因——那正是把旧结论贴到新运行上。
     */
    public boolean receipt(Receipt receipt) {
        if (receipt == null) {
            return false;
        }
        long receiptId = receipt.getProjectionId();
        Track track = tracks.get(Long.valueOf(receiptId));
        if (track == null) {
            // 只有带运行信息的回执才允许建立一条新的运行状态
            if (receipt.getRun() == null && receipt.getOutcome() == null) {
                return false;
            }
            // 墓碑：只挡"在删除之前产生、删除之后才到"的回执——判据是**回执自己的观测序号**。
            // 不能拿全局清单水位来判：成功的 CANCEL 是"先广播删除清单、紧接着发终态回执"，
            // 用清单水位会把那条**更新鲜**的终态一起吞掉（本轮 astra 阻断 B4，正常同序即可复现）
            Long tombstone = tombstones.get(Long.valueOf(receiptId));
            if (tombstone != null && receipt.getRevision() <= tombstone.longValue()) {
                return false;
            }
            track = trackOf(receiptId);
        }
        // FILL 可能先换代再因旧 requestId 早退，不能只在返回 true 时作废组合清单。
        cachedView = null;
        if (receipt.getOperation() == Operation.FILL) {
            if (receipt.getRun() != null) { adoptProjectionEpoch(track, receipt.getRun().getEpoch()); }
            Track supply = track.supplies.get(receipt.getSupplyMode());
            if (supply == null && receipt.getRun() == null) { return false; }
            track = supply == null ? supplyTrack(track, receipt.getSupplyMode()) : supply;
        }
        if (receipt.getRequestId() > 0L && receipt.getRequestId() < track.requestId) { return false; }
        if (receipt.getRequestId() > 0L) {
            track.requestId = receipt.getRequestId();
            track.requestPending = false;
        }
        RunOutcome outcome = receipt.getOutcome();
        if (outcome != null) {
            RunIdentity id = outcome.getIdentity();
            if (adoptRun(track, id)) {
                track.runRequestId = receipt.getRequestId();
                finish(track, outcome, receipt.getRevision());
                track.presenceRevision = Math.max(track.presenceRevision, receipt.getRevision());
                track.feedbackDelivered = true;
                track.lastReceipt = receipt;
                return true;
            }
            // **终态已经由可靠视图记下，不等于这条回执没有价值**：视图不产生反馈，完成 / 失败提示与
            // 失败定位只能由回执交付（服务端本来就是"先广播终态视图、再发终态回执"）。所以同一次运行的
            // 终态回执即使没能再 finish 一次，也要把反馈交付一次；重投的同一条则不再交付第二遍。
            // 更旧的运行仍然整条不采信——那会把旧结论贴到当前运行上（本轮 astra 阻断 C3）。
            if (isCurrentRun(track, id) && !track.feedbackDelivered) {
                track.feedbackDelivered = true;
                track.lastReceipt = receipt;
                return true;
            }
            return false;
        }
        RunIdentity accepted = receipt.getRun();
        if (accepted != null && !receipt.isSettled()) {
            boolean adopted = adoptRun(track, accepted);
            if (adopted) {
                track.runRequestId = receipt.getRequestId();
                track.requestPending = false;
                track.lastReceipt = receipt;
                // 受理是一条生命周期事实：记下它的观测序号，清单从此必须比它更新才能清退
                track.presenceRevision = Math.max(track.presenceRevision, receipt.getRevision());
            }
            return adopted;
        }
        track.lastReceipt = receipt;
        return false;
    }

    /**
     * 接收一帧 realtime 读数。
     *
     * @param snapshot 运行快照
     * @param sequence realtime 信封序号（服务端全局递增，MAX_VALUE 后回到 0）
     * @param now      当前纳秒时刻
     * @return 是否被采纳
     */
    public boolean receive(RunSnapshot snapshot, int sequence, long now) {
        if (snapshot == null || sequence < 0) {
            return false;
        }
        RunIdentity identity = snapshot.getIdentity();
        // **未知投影不建状态**：可丢通道收到一个从没见过的 id，说明它不是我们的目标；
        // 为它建档只会让这张表随任意 id 无界增长
        Track projection = tracks.get(Long.valueOf(identity.getProjectionId()));
        Track track = projection == null ? null : identity.getOperation() == Operation.FILL.getCode()
            ? projection.supplies.get(identity.getSupplyMode()) : projection;
        if (track == null) {
            return false;
        }
        if (!track.epochInitialized || identity.getEpoch() != track.epoch) {
            // 世代还没建立，或这条读数属于已经过去的世代：可丢通道不得自己建立事实
            return false;
        }
        if (track.terminal || !identity.sameRun(track.identity) || identity.getAttempt() != track.attempt) {
            // 已终态的运行不可复活；不是当前运行（更旧、或尚未被可靠通道采纳的更新）的帧一律拒
            return false;
        }
        if (track.sequence >= 0) {
            long distance = ((long) sequence - track.sequence) & Integer.MAX_VALUE;
            if (distance == 0L || distance >= (1L << 30)) {
                return false;
            }
        }
        if (identity.getOperation() != Operation.FILL.getCode()
            && !operationMatchesState(identity.getOperation(), stateOf(identity.getProjectionId()))) {
            return false;
        }
        // 两条通道共用一个采纳入口：修订号不够新就什么都不动。
        // **水位只在采纳之后推进**：被修订号拒掉的帧不该替当前运行抬高序号水位
        if (!adoptReading(track, snapshot, now)) {
            return false;
        }
        cachedView = null;
        track.sequence = sequence;
        return true;
    }

    /** @return 当前目标最近一次运行终态；没有过终态时为 null */
    public RunOutcome outcome() { return outcome(target); }

    public RunOutcome outcome(long projectionId) {
        Track track = tracks.get(Long.valueOf(projectionId));
        return track == null ? null : track.outcome;
    }

    /** @return 当前目标的最近一次读数；无则 null */
    public RunSnapshot reading() { return reading(target); }

    public RunSnapshot reading(long projectionId) {
        Track track = tracks.get(Long.valueOf(projectionId));
        return track == null ? null : track.reading;
    }

    /** @return 当前目标最近一次被采纳的投影读数；任务卡的目标进度只从此权威镜像读取 */
    public ProjectionReadout readout() { return readout(target); }

    public ProjectionReadout readout(long projectionId) {
        Track track = tracks.get(Long.valueOf(projectionId));
        return track == null ? null : track.readout;
    }

    /** 请求级失败不终结已有运行；HUD 保留本次请求错误，下一次请求清除。 */
    public String requestFailureKey(long projectionId) {
        Track track = tracks.get(Long.valueOf(projectionId));
        if (track == null) return null;
        if (track.localFailureKey != null) return track.localFailureKey;
        Receipt receipt = track.lastReceipt;
        return receipt != null && receipt.getOperation() == Operation.BUILD
            && receipt.getRequestId() == track.requestId && !track.requestPending
            && receipt.getRun() == null && receipt.getStatus() != club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status.SUCCESS
            ? club.heiqi.qz_architect.client.placement.PlacementStatusKeys.keyOf(receipt.getStatus()) : null;
    }

    public void requestFailed(long projectionId, String key) {
        Track track = tracks.get(Long.valueOf(projectionId));
        if (track != null) { track.localFailureKey = key; track.requestPending = false; }
    }

    /** 本地发送失败只结束精确的待确认请求，不建立 track、不清掉既有运行事实。 */
    public void supplyRequestFailed(long projectionId, SupplyMode mode, long requestId, String failureKey) {
        Track projection = tracks.get(Long.valueOf(projectionId));
        Track supply = projection == null ? null : projection.supplies.get(mode);
        if (supply != null && supply.requestPending && supply.requestId == requestId) {
            supply.requestPending = false;
            supply.localFailureKey = failureKey;
        }
    }

    /** 动作账只来自服务端快照；旧快照缺扩展时返回 null，绝不把未知显示成零。 */
    public BuildActionCounters actionCounters() {
        RunSnapshot snapshot = reading();
        return snapshot == null || !snapshot.hasActionCounters() ? null : snapshot.getActionCounters();
    }

    /** 当前段计划状态只来自当前读数，不跨段缓存。 */
    public SegmentPlanState segmentPlanState() {
        RunSnapshot snapshot = reading();
        return snapshot == null ? SegmentPlanState.UNKNOWN : snapshot.getSegmentPlanState();
    }

    public long segmentPlannedActions() {
        RunSnapshot snapshot = reading();
        return snapshot == null ? -1L : snapshot.getSegmentPlannedActions();
    }

    public boolean segmentActionPlanningEnabled() {
        RunSnapshot snapshot = reading();
        return snapshot != null && snapshot.isSegmentActionPlanningEnabled();
    }

    public boolean isStale(long now) {
        Track track = tracks.get(Long.valueOf(target));
        return track != null && track.reading != null && now - track.receivedAt >= STALE_NANOS;
    }

    public boolean isAwaiting() {
        Track track = tracks.get(Long.valueOf(target));
        return track != null && track.reading == null && !track.terminal && isInFlight(stateOf(target));
    }

    public boolean isRequestPending() { return isRequestPending(target); }

    public boolean isRequestPending(long projectionId) {
        Track track = tracks.get(Long.valueOf(projectionId));
        return track != null && track.requestPending;
    }

    /**
     * @param id 投影 id
     * @return 这份投影在<b>被采纳的事实</b>里是否仍然存在
     *
     * <p><b>它是给消费侧用的，不是给门控用的</b>：控制器要判断"当前操作目标是否还在"，而清单里
     * "没看见"某份投影只说明那份清单旧——存在性屏障可能正因如此保留了它的运行状态。只按清单清目标，
     * 就会把一份仍在跑的投影从操作目标里抹掉，而这里其实是知道的（本轮 astra 阻断 B3 的消费侧）。</p>
     *
     * <p><b>判据是"它出现在最近一次被采纳的清单里"</b>（{@link Track#present}），<b>不是"表里有条目"</b>：
     * 运行记账也会建条目——一次已删除投影的 CANCEL 终态仍要保存运行结果，{@code requested} 也会为一次
     * 本机请求建档。保存运行结果不证明投影还存在，拿条目当存在会让控制器长期保留一个已经删掉的操作目标
     * （先收到 CANCEL 终态、后收到删除清单的那条序列；本轮 astra 阻断 C2）。</p>
     *
     * <p>条目被存在性屏障保下来（清单比该投影已知事实旧）时 {@code present} 保持上一次采信的值：
     * 屏障的作用正是"这份清单没资格宣布它消失"。</p>
     */
    public boolean exists(long id) {
        Track track = tracks.get(Long.valueOf(id));
        return track != null && track.present;
    }

    /**
     * 当前<b>被采纳的清单</b>：列表 / 世界框 / 移动入口与门控共用同一份有效事实。
     *
     * <p><b>为什么不能直接把服务端那一份交给 UI</b>：原始清单里可能混着被存在性屏障挡下的旧行
     * （它比该投影已知的生命周期事实旧）。交给 UI 就会出现旧终态与保住的当前运行并列、旧缺项让列表与框
     * 消失（本轮 astra 阻断 C1）。这里按投影取"最后一次被采纳的那一行"，因此每一行都经过了屏障。</p>
     *
     * <p>顺序按投影 id 升序：服务端本来就按 id 升序下发，列表顺序与高亮下标因此保持一致。</p>
     *
     * @return 被采纳的有效清单；还没有收到过任何清单时为 null
     */
    public View effectiveView() {
        if (viewRevision <= 0L) {
            return null;
        }
        if (cachedView != null) {
            return cachedView;
        }
        List<ProjectionReadout> rows = new ArrayList<ProjectionReadout>(tracks.size());
        List<Long> ids = new ArrayList<Long>(tracks.keySet());
        Collections.sort(ids);
        for (Long id : ids) {
            Track track = tracks.get(id);
            // **只交付"存在"的投影**：一次成功 CANCEL 之后运行记账仍要留着（终态与首失败要可查），
            // 但列表 / 世界框 / 移动入口都不该再看到一个已经删掉的投影（本轮 astra 阻断 C2）
            if (track.readout != null && track.present) {
                rows.add(withSupplies(track));
            }
        }
        cachedView = new View(rows, viewRevision);
        return cachedView;
    }

    /**
     * 服务端明确回答"这个 id 不存在"时调用：把该投影的运行记账与墓碑一并作废。
     *
     * <p><b>为什么需要它</b>：存在性屏障只能按序号判断"这份清单没资格宣布它消失"，而
     * {@code PROJECTION_NOT_FOUND} 是服务端对<b>该 id 本身</b>的权威回答——比任何清单水位都直接。
     * 没有这条出口时，控制器会保留死目标并反复失败（本轮 astra 阻断 C2 的后半）。</p>
     */
    public void forget(long id) {
        Long key = Long.valueOf(id);
        if (tracks.remove(key) != null) cachedView = null;
        tombstones.remove(key);
    }

    public void clear() {
        cachedView = null;
        target = 0L;
        viewRevision = -1L;
        tracks.clear();
        tombstones.clear();
    }

    /**
     * 建立或切换这条 track 所属的运行世代（跨世代清理）。
     *
     * <p><b>为什么要单独成一步</b>：换代本质是一次<b>状态清理</b>——跨世代的观测序号没有可比性，
     * 上一世代的存在性负水位（成功 CANCEL 的终态、受理、读数都会抬高它）不能拿来裁决新世代的事实。
     * 因此在"用世代内的水位裁决某个事实"之前，必须先对账这条 track 的 epoch；
     * 否则 {@code updateView} 会先按旧水位拒绝新世代第一条可靠含项清单，再被 reset 擦掉刚写下的正水位
     * （本轮 astra 阻断 E1：状态类已经接受新 epoch / 新 run / 新 readout，exists 与有效行却仍为空）。</p>
     *
     * <p>只由可靠来源调用（视图与回执经 {@code adoptRun}，或 {@code updateView} 在裁决存在性前显式对账）；
     * realtime 帧不得建立世代（见 {@code receive}）。</p>
     */
    private static void adoptEpoch(Track track, RunIdentity incoming) {
        if (incoming == null || (track.epochInitialized && incoming.getEpoch() == track.epoch)) {
            return;
        }
        reset(track, incoming.getEpoch());
        // 这条身份本身就是新世代的第一条运行事实：attempt 直接建立，
        // 使紧随其后的 adoptRun 只做同世代内的 attempt 比较，行为与"在里面办换代"完全一致
        track.attempt = incoming.getAttempt();
        track.maxAttempt = incoming.getAttempt();
        track.identity = incoming;
    }

    /**
     * 采纳一次可靠来源给出的运行身份。
     *
     * @return 是否应当把随身份一起到达的观测计入这次运行
     *         （false ＝ 它属于一次更旧的运行，或属于一次已经终态的运行，必须丢弃）
     */
    private static boolean adoptRun(Track track, RunIdentity incoming) {
        if (incoming == null) {
            return false;
        }
        if (!track.epochInitialized || incoming.getEpoch() != track.epoch) {
            // 可靠通道有序：epoch 不同就是换届（进程重启、换服）。跨世代的身份与序号水位没有可比性，
            // 整条状态从头开始，旧世代此后一律拒收。调用方若已先走 adoptEpoch，这里不会被走到。
            adoptEpoch(track, incoming);
            return true;
        }
        if (incoming.getAttempt() < track.maxAttempt) {
            // 比本世代见过的最大运行还旧：它的任何事实都不能再改变现状。**这里必须比 maxAttempt
            // 而不是比 attempt**——attempt 会被 clearActivity 清零，用它会允许旧运行的终态帧在
            // 一次合法清退之后重新生效
            return false;
        }
        if (incoming.getAttempt() == track.maxAttempt) {
            // 同一次运行：只有它**仍是活动身份**时才继续采纳。clearActivity 会把 attempt 清零而保留
            // maxAttempt——"已清退的同一次运行"若按等号放行，它的旧终态帧会重新 finish，本轮
            // "清退之后旧终态不得再生效"的承诺就形同虚设（本轮 astra 阻断 B2）。
            // 也不要在等号分支把 attempt 填回去：那等于复活一次已经清退的运行。
            return track.attempt == track.maxAttempt && !track.terminal && incoming.sameRun(track.identity);
        }
        // 更新的运行：上一次运行的读数与终态都不再属于当前事实
        track.attempt = incoming.getAttempt();
        track.maxAttempt = incoming.getAttempt();
        track.identity = incoming;
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.revision = -1L;
        track.receivedAt = 0L;
        track.sequence = -1;
        // **"本运行是否已交付反馈"属于这一次运行，不是投影级事实**：上一轮交付过就留着 true，
        // 会让下一轮"终态清单先到、回执后到"的那条正常路径（服务端本来就是先广播终态清单再发回执）
        // 被判成"已经交付过"而丢掉完成/失败提示。此前只有 clearActivity / 换代这类旁路会偶然清掉它，
        // 而带 outcome 的终态清单并不经过那条旁路（本轮 astra 阻断 D1）。
        track.feedbackDelivered = false;
        return true;
    }

    /**
     * @return 这条身份是不是<b>本世代当前这一次</b>运行（不论它是否已经终态）
     *
     * <p>它与 {@link #adoptRun} 的区别是"能不能再改变状态"：已经终态的同一次运行不该重复 {@code finish}，
     * 但它仍然<em>是</em>这一次运行——终态反馈的交付与档位的校正都要靠这个判断，而不是靠
     * {@code adoptRun} 的返回值（后者会把"已终态"与"更旧的运行"混成同一个 false）。</p>
     */
    private static boolean isCurrentRun(Track track, RunIdentity identity) {
        return identity != null
            && track.epochInitialized
            && identity.getEpoch() == track.epoch
            && identity.sameRun(track.identity)
            && identity.getAttempt() == track.maxAttempt
            // **已清退的运行不是"当前运行"**：清单判定它已经不在途，clearActivity 把活动身份清零。
            // 少了这个条件，清退之后一条等号 attempt 的旧终态又会以"交付反馈"的名义被采信，
            // 那正是 B2 修掉的复活路径换了个入口回来。
            && track.attempt == track.maxAttempt;
    }

    /**
     * 采纳一行清单给出的<b>档位与读数行</b>，供门控与 UI 消费。
     *
     * <p>只按 {@link Track#stateRevision} 判新旧：档位是"该投影现在的样子"，与运行身份、读数修订号
     * 各管一段。没有独立水位时，终态回执带来的 {@code terminal} 会顺带把档位更新也一起挡住
     * （本轮 astra 建议 S1）。</p>
     */
    private static void adoptReadout(Track track, ProjectionReadout row, long revision) {
        if (row == null || revision <= track.stateRevision) {
            return;
        }
        track.stateRevision = revision;
        track.state = row.getState();
        track.readout = row;
    }

    /**
     * 采纳一次读数——<b>可靠视图与 realtime 帧唯一的共用水位判据</b>。
     *
     * <p>只比观测修订号，不比"哪条通道更权威"：可靠通道也会迟到，可丢通道也可能先到。
     * 两条通道各自直接赋值就会互相覆盖（迟到的 realtime 帧能把相位从校验退回安装）。</p>
     *
     * @return 是否被采纳（修订号更大）
     */
    private static boolean adoptReading(Track track, RunSnapshot snapshot, long now) {
        if (snapshot.getRevision() <= track.revision) {
            return false;
        }
        track.revision = snapshot.getRevision();
        track.reading = snapshot;
        track.receivedAt = now;
        // 一条带身份的有效读数同样是"这次运行存在"的事实：清单从此必须比它更新才能清退
        track.presenceRevision = Math.max(track.presenceRevision, snapshot.getRevision());
        return true;
    }

    /**
     * 改写"这份投影是否存在"，**只有比已记录的存在性事实更新时才生效**。
     *
     * <p><b>它挡的是什么</b>：较旧的正事实（一份含该 id、但产生于成功 CANCEL 之前的清单）不得翻转
     * 较新的负事实。判据是观测序号，与"清单整体是否比上一个清单新"无关——一份清单可以整体更新，
     * 其中某一行却仍然比该投影已知的生命周期事实旧。</p>
     *
     * <p><b>没有证明的</b>：这里只保证同源序号可比时的单调性；跨连接、跨世代的序号不可比，
     * 那由 {@code reset} 与连接层负责，不在本方法的判据内。</p>
     *
     * @param present  这条事实声称的存在性
     * @param revision 该事实的观测序号
     */
    private static void adoptPresence(Track track, boolean present, long revision) {
        if (revision <= track.presentRevision) {
            return;
        }
        track.presentRevision = revision;
        track.present = present;
    }

    private static void reset(Track track, int epoch) {
        // 三个意图共享世代，但首次建立 BUILD 身份不能清掉同世代已受理的供料。
        Iterator<Track> supplies = track.supplies.values().iterator();
        while (supplies.hasNext()) {
            Track supply = supplies.next();
            if (supply.epochInitialized && supply.epoch != epoch) { supplies.remove(); }
        }
        track.lastReceipt = null;
        track.identity = null;
        track.epochInitialized = true;
        track.epoch = epoch;
        track.attempt = 0L;
        track.maxAttempt = 0L;
        // 换代后观测序号水位从头开始：上一世代的序号在新世代没有可比性
        track.presenceRevision = 0L;
        // 存在性水位同样从头开始；present 本身是投影级事实，沿用换代前的取值，
        // 等新世代的第一份清单来重新声明它是否还在。
        // **调用契约**：这一步必须在用新世代的事实裁决存在性之前完成——否则新世代的正事实会先被
        // 上一世代的负水位拒绝，随后又在这里被归零（updateView 已按此顺序先对账 epoch，见其循环首段）。
        track.presentRevision = -1L;
        track.stateRevision = -1L;
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.revision = -1L;
        track.receivedAt = 0L;
        track.sequence = -1;
        track.requestPending = false;
        // 反馈是否交付属于"这一次运行"，换代即作废；present / readout 是投影级事实，保留
        track.feedbackDelivered = false;
    }

    /**
     * 该投影已经不在途：把"有运行"的一切痕迹清掉（终态载荷与身份由后续的终态帧或视图给出）。
     *
     * <p>只允许在<b>更新</b>的清单上调用——旧清单说"它不在途"是过时信息，照它清会把正在跑的运行抹掉。</p>
     */
    private static void clearActivity(Track track) {
        // **不清 maxAttempt 与 presenceRevision**：它们记录"本世代已经见过哪些事实"，
        // 清掉就等于允许旧运行的终态帧与旧清单重新生效（见 Track 的字段说明）。
        // **也不清 state / stateRevision / readout**：它们由 adoptReadout 在这条路径之前刚更新过——
        // 这份清单被采信了"它已经不在途"，档位就该是清单里那一档，而 readout 是该投影仍然存在的事实。
        track.attempt = 0L;
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.revision = -1L;
        track.receivedAt = 0L;
        track.sequence = -1;
        track.requestPending = false;
        track.feedbackDelivered = false;
    }

    /**
     * @param revision 带出这条终态的事实的观测序号（视图或回执），用于给存在性事实排序
     */
    private static void finish(Track track, RunOutcome outcome, long revision) {
        track.terminal = true;
        track.outcome = outcome;
        track.reading = null;
        track.revision = -1L;
        track.receivedAt = 0L;
        track.requestPending = false;
        // 成功的 REMOVE 说明这份投影已经被移除；CANCEL 也保留同一删除墓碑语义。
        // 终态是存在性的反面证据，而不是投影仍存在的事实。
        if (outcome.getPhase() == RunPhase.DONE
            && (outcome.getIdentity().getOperation() == Operation.CANCEL.getCode()
                || outcome.getIdentity().getOperation() == Operation.REMOVE.getCode())) {
            adoptPresence(track, false, revision);
        }
    }

    private static void adoptProjectionEpoch(Track projection, int epoch) {
        if (!projection.epochInitialized) {
            projection.epochInitialized = true;
            projection.epoch = epoch;
        } else if (projection.epoch != epoch) {
            reset(projection, epoch);
        }
    }

    private static Track supplyTrack(Track projection, SupplyMode mode) {
        Track track = projection.supplies.get(mode);
        if (track == null) {
            track = new Track();
            projection.supplies.put(mode, track);
        }
        return track;
    }

    private static long latestPresence(Track projection) {
        long revision = projection.presenceRevision;
        for (Track supply : projection.supplies.values()) {
            revision = Math.max(revision, supply.presenceRevision);
        }
        return revision;
    }

    private static void updateSupplies(Track projection, ProjectionReadout row, long revision, long now) {
        for (SupplySnapshot supply : row.getSupplies()) {
            adoptProjectionEpoch(projection, supply.getIdentity().getEpoch());
            Track track = supplyTrack(projection, supply.getMode());
            // 请求等待和运行观测分别结算：旧运行仍可结束，但不能替新请求解除等待。
            boolean preservePending = track.requestPending && supply.getRequestId() < track.requestId;
            if (adoptRun(track, supply.getIdentity())) {
                track.runRequestId = supply.getRequestId();
                if (track.requestId <= supply.getRequestId()) {
                    track.requestId = supply.getRequestId();
                    track.requestPending = false;
                }
                if (supply.getOutcome() != null) {
                    finish(track, supply.getOutcome(), revision);
                } else if (supply.getRun() != null) {
                    adoptReading(track, supply.getRun(), now);
                }
                track.presenceRevision = Math.max(track.presenceRevision, revision);
            }
            if (preservePending) track.requestPending = true;
        }
        for (Map.Entry<SupplyMode, Track> entry : projection.supplies.entrySet()) {
            boolean present = false;
            for (SupplySnapshot supply : row.getSupplies()) {
                if (supply.getMode() == entry.getKey()) { present = true; break; }
            }
            Track track = entry.getValue();
            if (!present && !track.requestPending && revision > track.presenceRevision) {
                clearActivity(track);
            }
        }
    }

    private static SupplySnapshot supplySnapshot(SupplyMode mode, Track track) {
        if (track == null || track.identity == null || track.attempt == 0L || track.runRequestId <= 0L) {
            return null;
        }
        SupplySnapshot cached = track.supplySnapshot;
        if (cached == null || cached.getRequestId() != track.runRequestId
            || cached.getIdentity() != track.identity || cached.getRun() != track.reading
            || cached.getOutcome() != track.outcome) {
            track.supplySnapshot = new SupplySnapshot(mode, track.runRequestId, track.identity, track.reading, track.outcome);
        }
        return track.supplySnapshot;
    }

    /** 行级材料读数与三个运行水位各自采纳；只组合已采纳事实，不重新推断业务状态。 */
    private static ProjectionReadout withSupplies(Track track) {
        ProjectionReadout row = track.readout;
        List<SupplySnapshot> supplies = new ArrayList<SupplySnapshot>();
        for (SupplyMode mode : SupplyMode.values()) {
            SupplySnapshot supply = supplySnapshot(mode, track.supplies.get(mode));
            if (supply != null) { supplies.add(supply); }
        }
        // 每份投影只保留当前组合行；不可变事实引用改变才失效，删除 track 时一并释放。
        // 使面板能跳过无事件帧的材料列表与本地化重建。
        if (track.composedSource == row && track.composedReadout != null
            && track.composedReadout.getSupplies().equals(supplies)) return track.composedReadout;
        track.composedSource = row;
        track.composedReadout = new ProjectionReadout(row.getId(), row.getOwnerName(), row.getState(), row.getDimension(),
            row.getOriginX(), row.getOriginY(), row.getOriginZ(), row.getBox(), row.getTransform(),
            row.getDone(), row.getTotal(), row.isTruncated(), row.getMaterials(), row.getRun(), row.getOutcome(),
            row.getIdentity(), row.isBudgetEnabled(), row.getClosingRecipient(), row.getClosingRequestId(),
            row.getBudgetStatus(), row.getBudgetGeneration(), row.getBudgetScannedPrefix(), row.getBudgetExpectedVolume(),
            row.getDemandStatus(), supplies, row.getLayerOrder());
        // 观察摘要属于同一份授权 readout，重组材料供给行时不能把它丢掉。
        if (row.getObservation().isPresent()) {
            track.composedReadout.withObservation(row.getObservation()).withBlueprintDigest(row.getBlueprintDigest());
            if (row.getObservationDelta() != null) { track.composedReadout.withObservationDelta(row.getObservationDelta()); }
        }
        return track.composedReadout;
    }

    private Track trackOf(long id) {
        Long key = Long.valueOf(id);
        Track track = tracks.get(key);
        if (track == null) {
            track = new Track();
            tracks.put(key, track);
        }
        return track;
    }

    private static boolean containsProjection(View view, long id) {
        for (ProjectionReadout row : view.getProjections()) {
            if (row.getId() == id) {
                return true;
            }
        }
        return false;
    }

    /**
     * 运行由哪类操作发起，必须与投影当前档位一致。
     *
     * <p>它取代了旧的"按子相位白名单"判据：子相位名在三种作业里重叠（{@code ROLLBACK} 谁都有），
     * 而 {@code operation} 是身份自带的、不会歧义的事实。{@code MARKED / COMPLETE} 没有在途运行，
     * 因此不接受任何帧。</p>
     */
    private static boolean operationMatchesState(int operation, ProjectionState state) {
        if (state == ProjectionState.BUILDING) {
            return operation == Operation.BUILD.getCode();
        }
        return false;
    }

    /**
     * @return 该投影**最后一次被采纳**的档位；没有可采信的事实时为 null
     *
     * <p><b>为什么不再查原始清单</b>：清单里的一行可能因为存在性屏障而未被采纳（它比该投影已知的
     * 生命周期事实旧）。门控若仍读那一行，一份"旧于受理、新于上一个清单"的清单就能把当前运行判成
     * "不在途"，后续 realtime 帧在 {@code operationMatchesState} 处被拒。档位因此与身份、读数一样，
     * 只按"被采纳的事实"记账。</p>
     */
    private ProjectionState stateOf(long id) {
        Track track = tracks.get(Long.valueOf(id));
        return track == null ? null : track.state;
    }

    private static boolean isInFlight(ProjectionState state) {
        return state == ProjectionState.BUILDING;
    }

    /** 一份投影的运行观测状态；{@code epochInitialized} 为假时 {@code attempt} 不参与比较。 */
    private static final class Track {

        private final Map<SupplyMode, Track> supplies = new EnumMap<SupplyMode, Track>(SupplyMode.class);
        private RunIdentity identity;
        private SupplySnapshot supplySnapshot;
        private ProjectionReadout composedSource;
        private ProjectionReadout composedReadout;
        private long requestId;
        private long runRequestId;
        private Receipt lastReceipt;
        private String localFailureKey;

        /**
         * 世代是否已经建立。
         *
         * <p><b>为什么用独立标记而不是"epoch == 0 表示未建立"</b>：服务端 epoch 是随机 int，
         * <b>0 是合法取值</b>。用某个取值兼职"未初始化"会让那一代会话的 realtime 帧被永久拒收，
         * 并让 {@code adoptRun} 每次都按换代重置——连 attempt 防线也一起失效。表达状态就用状态本身。</p>
         */
        private boolean epochInitialized;
        private int epoch;
        /** 当前活动运行的 attempt；{@code clearActivity} 会把它清零。 */
        private long attempt;
        /**
         * 本世代<b>已见的最大 attempt，只增不减</b>。
         *
         * <p>它回答"这次运行是不是已经过去了"：清单可以清掉"当前活动身份"（{@code attempt}），
         * 却<b>不能</b>把"本世代见过哪次运行"一起清掉——否则旧运行的终态帧会在清退之后重新生效。
         * 只有换代（{@code reset}）才把它归零。</p>
         */
        private long maxAttempt;
        /**
         * 存在性屏障：该投影最近一次<b>生命周期事实</b>（受理 / 终态 / 带身份的可靠读数）的观测序号。
         *
         * <p>清单只有在自己的序号比它更大时，才有资格说"这份投影已经不在途 / 已被删除"。</p>
         */
        private long presenceRevision;
        /** 当前 attempt 是否已收到终态；终态之后不得再被任何通道复活。 */
        private boolean terminal;
        private RunOutcome outcome;
        /**
         * 该投影<b>最后一次被采纳</b>的档位；不被清单里"未被采纳"的行改写。
         *
         * <p>门控与"是否在等待"读它而不是原始清单那一行——否则一份插在"受理"与"上一个清单"之间的
         * 旧清单能靠改档位把当前运行的可观测性掐掉。</p>
         */
        private ProjectionState state;
        /**
         * 档位与 {@link #readout} 最后一次被采纳时的观测序号；-1 ＝ 还没有被采纳过任何一行。
         *
         * <p><b>为什么档位也要独立水位</b>：终态回执（不带档位）会让运行进入 {@code terminal}，
         * 之后同一次运行的终态清单行会被"终态不得重复 finish"的防重挡住。若档位更新与那条防重共用
         * 同一个返回值，这次运行就永远停在旧档位（本轮 astra 建议 S1）。两者是两件事：<b>不必再迁移</b>
         * 与<b>不该再更新档位</b>并不等价。</p>
         */
        private long stateRevision = -1L;
        /**
         * 该投影<b>最后一次被采纳</b>的清单行，用于给列表 / 世界框 / 移动入口提供同一份有效事实。
         *
         * <p><b>为什么消费侧不能再读原始清单</b>：原始清单里的一行可能是被存在性屏障挡下的旧行
         * （它比该投影已知的生命周期事实旧）。把它交给 UI，旧终态会与保住的当前运行并列显示、
         * 旧缺项清单会让列表与框消失（本轮 astra 阻断 C1）。只有被采纳的行才写这里。</p>
         */
        private ProjectionReadout readout;
        /**
         * 该投影是否出现在<b>最近一次被采纳的清单</b>里；只有 {@code updateView} 会置真。
         *
         * <p><b>为什么不能拿"表里有条目"当"投影存在"</b>：运行记账也会建条目——一次已删除投影的
         * CANCEL 终态仍要保存运行结果，{@code requested} 也会为一次本机请求建档。<b>保存运行结果
         * 不证明投影还存在</b>，把两者混同会让控制器长期保留一个已经删掉的操作目标
         * （本轮 astra 阻断 C2）。</p>
         */
        private boolean present;
        /**
         * {@link #present} 最后一次被改写时的观测序号；-1 ＝ 还没有任何存在性事实。
         *
         * <p><b>为什么存在性也要水位</b>：它是"在 / 不在"这一个事实的两种取值，必须能比较新旧。
         * 没有它时，清单行无条件置真 ⇒ 一份"比上一次清单新、却比成功 CANCEL 终态旧"的含项清单
         * 能把负事实翻回正事实，已删除的投影连同有效行与操作目标一起复活（本轮 astra 阻断 D2）。</p>
         *
         * <p>它与 {@link #presenceRevision} 分工不同：后者是"清单有没有资格清退 / 删除这条 track"的屏障，
         * 前者只回答"这份投影现在算不算存在"。</p>
         */
        private long presentRevision = -1L;
        /**
         * 这一次运行的<b>终态反馈</b>是否已经交付给玩家；只有带回执的终态才置真。
         *
         * <p>可靠视图抢先 {@code finish} 时不置真：视图不是回执、不产生反馈，随后的同一次运行终态回执
         * 仍要把完成 / 失败提示与失败定位交付一次；而重复投递的同一条回执不会再交付第二遍
         * （本轮 astra 阻断 C3）。</p>
         */
        private boolean feedbackDelivered;
        private RunSnapshot reading;
        /** 当前读数的观测修订号；-1 ＝ 还没有读数。可靠与可丢两条通道共用它判新旧。 */
        private long revision = -1L;
        private long receivedAt;
        /** realtime 序号水位；-1 ＝ 该运行还没有可比较的读数。只约束可丢通道自身。 */
        private int sequence = -1;
        private boolean requestPending;
    }
}
