package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.UploadContentCache;
import club.heiqi.qz_architect.blueprint.transfer.UploadReception;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 服务端的上传收件箱：把"这份蓝图的字节"从客户端搬到服务端，收齐并验明正身之后才交给业务层。
 *
 * <p><b>它为什么独立于创建</b>：创建（{@code ServerProjectionRegistry#create}）要的是一份完整的字节，
 * 而字节是怎么过来的与创建该怎么判毫无关系。拆开之后，创建路径一行没改就仍然只看见 {@link CreateRequest}，
 * 上传路径则可以单独按"分片、乱序、重传、命中复用"这套规则演进。</p>
 *
 * <p><b>会话身份是内容摘要，不是请求 id</b>：一次传输搬的是"某一份字节"，与"这次要把它放到哪"无关。
 * 玩家改了位置再提交、或上一次提交超时后重来，只要字节没变，已收的片就该继续算数——这正是断点续传
 * 能成立的前提。请求 id 只用于把答复对上是哪一次提交。</p>
 *
 * <p><b>三种收尾</b>：字节命中已有内容 ⇒ 整份免传，直接交付；字节收齐且摘要相符 ⇒ 记入缓存并交付；
 * 摘要不符 ⇒ 回一条创建失败回执（{@code MALFORMED_BLUEPRINT}），客户端据此结束本次提交。上传<b>不</b>
 * 自造失败码——同一件事在玩家那里只该有一种说法。</p>
 *
 * <p><b>有界接收，声明值不换取分配</b>：begin 声明的字节数只用于三处——与业务限额比一次、与已收
 * 进度核对、作为 {@link UploadReception} 的强制收片预算；计划的片数先过协议可信上限
 * （{@code MAX_UPLOAD_SHARDS}，与 UploadStatus 位图字段的值域同源），否则一个百字节 begin 帧就能让
 * 接收侧按荒谬片数预分配位图与三个 per-shard 数组（片数完全由客户端声明决定，声明字节是免费的，
 * 所以夹取只能靠绝对上限，不能靠"与声明总字节成比例"）。收片走 {@link UploadReception} 的有界接收会话
 * （片头校验＋逐片 CRC、重复/乱序可校验接收、同片号冲突载荷拒绝不静默覆盖、逐片落临时存储），
 * 不以拼成整包内存数组作为完成条件。收齐且整体摘要（header 纳入双方相同口径）通过才产出一次。
 * 一个 begin 帧加一个合法片撬不动任何大分配。</p>
 *
 * <p><b>本类不碰网络</b>：回发、交付与限额查询都经 {@link Uplink}，仓内用例可以用假实现直接压
 * "乱序 / 缺片 / 摘要不符 / 命中复用 / 重发 begin 不重复创建"，不必起服务端。</p>
 */
public final class ServerUploadInbox<P> {

    /**
     * 一次上传多久没有进展就作废。
     *
     * <p>取值比客户端重发 begin 的节奏（15 秒）宽出数倍：客户端第一次重发时旧会话必须还在，
     * 否则"断点续传"会退化成"每次重发都从头开始"。清场由这里的时间判定负责，不依赖客户端配合。</p>
     */
    public static final long SESSION_TIMEOUT_MILLIS = 60_000L;

    /** 收件箱要回给对端的东西；实现决定走哪条通道，收件箱只负责产出结论。 */
    public interface Uplink<P> {

        /**
         * @param player 提交者
         * @return 该提交者的稳定身份键；同一个键的两次提交是同一个人先后的两次提交
         */
        String ownerOf(P player);

        /**
         * @param player 提交者
         * @return 该玩家当前生效的蓝图字节上限，与创建受理用的是同一条判据
         */
        int effectiveLimitBytes(P player);

        /** 传输控制：还缺哪些片，或者别再发了。 */
        void status(P player, UploadStatus status);

        /** 字节齐了：交给业务层，回执由实现自己送。 */
        void deliver(P player, CreateRequest request);

        /** 上传本身就没成（摘要不符 / 超大 / 与在途会话对不上）：回一条创建失败回执，客户端据此结束提交。 */
        void reject(P player, long requestId, Status status);
    }

    private final UploadContentCache cache;
    private final Uplink<P> uplink;
    private final Map<String, Session> sessions = new LinkedHashMap<String, Session>();
    private final Map<String, Delivered> delivered = new LinkedHashMap<String, Delivered>();
    /**
     * 已经就"没有在途上传"警告过的归属者。
     *
     * <p>片会成百上千条地涌来（协商超时降级后的盲发、或会话刚被超时清掉），逐片打日志能刷满整屏；
     * 而这条路径要玩家做的事本来就是既定的——客户端重发 begin。下一次 begin 会把它清掉。</p>
     */
    private final Set<String> missingSessionWarned = new HashSet<String>();

    private ServerUploadInbox(UploadContentCache cache, Uplink<P> uplink) {
        this.cache = cache;
        this.uplink = uplink;
    }

    /**
     * @param cacheRoot 缓存目录（通常在世界目录下的 {@code qz_architect/upload-cache}）
     * @param uplink    回发端口
     * @return 收件箱
     */
    public static <P> ServerUploadInbox<P> open(Path cacheRoot, Uplink<P> uplink) {
        return new ServerUploadInbox<P>(new UploadContentCache(cacheRoot), uplink);
    }

    /**
     * 收到创建意图：要么命中已有内容直接交付，要么建/续一个上传会话并回当前进度。
     *
     * @param player 提交者
     * @param intent 创建意图（不含字节）
     */
    public void begin(P player, CreateIntent intent) {
        if (player == null || intent == null) {
            return;
        }
        long now = System.currentTimeMillis();
        expireIdleSessions(now);
        String owner = uplink.ownerOf(player);
        missingSessionWarned.remove(owner);
        ShardPlan plan;
        try {
            plan = intent.plan();
        } catch (IllegalArgumentException malformed) {
            // 声明的计划在自己的值域里就不成立（片数超出 int 域）：畸形声明，按既有失败答复口径拒绝
            QzArchitect.LOG.warn("Rejected blueprint upload from {}: its cell plan is out of range", owner);
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        }
        if (plan.shardCount() <= 0) {
            // 空计划没有片可收，位图答复也要求正片数；「0 个 cell 却声明了待送字节」是自相矛盾的声明
            QzArchitect.LOG.warn(
                "Rejected blueprint upload from {}: declared {} bytes with an empty cell plan",
                owner,
                Long.valueOf(intent.getTotalBytes()));
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        }
        if (plan.shardCount() > BlueprintPlacementProtocol.MAX_UPLOAD_SHARDS) {
            // 片数完全由客户端声明决定，接收侧却要按它分配位图与三个 per-shard 数组；声明字节是免费的，
            // 夹取只能靠绝对上限（审查 P1-4）。该上限与 UploadStatus 位图字段的值域同源：超过它的计划
            // 本来就无法被客户端解码，当场拒绝比收齐后卡死更诚实。
            QzArchitect.LOG.warn(
                "Rejected blueprint upload from {}: its plan declares {} shards, above the protocol limit {}",
                owner,
                Integer.valueOf(plan.shardCount()),
                Integer.valueOf(BlueprintPlacementProtocol.MAX_UPLOAD_SHARDS));
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        }

        // 收齐产出仍是一次性整档字节（单块连续内存，只能寻址到 int）：按业务结论当场拒绝，
        // 而不是等收齐产出时才炸——那时客户端已经白传了整份字节。
        if (intent.getTotalBytes() > Integer.MAX_VALUE) {
            QzArchitect.LOG.warn(
                "Rejected blueprint upload from {}: declared {} bytes, above what one buffer can hold",
                owner,
                Long.valueOf(intent.getTotalBytes()));
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.BLUEPRINT_TOO_LARGE);
            return;
        }

        // 与创建受理同一条判据（服务端生效上限）。放在收字节之前，否则客户端会把整份传完才被拒。
        int effectiveLimit = uplink.effectiveLimitBytes(player);
        if (effectiveLimit <= 0 || intent.getTotalBytes() > effectiveLimit) {
            QzArchitect.LOG.warn(
                "Rejected blueprint upload from {}: declared {} bytes, above the effective limit {}"
                    + " (client preference clamped by the server maxQzbpBytes limit)",
                owner,
                Long.valueOf(intent.getTotalBytes()),
                Integer.valueOf(effectiveLimit));
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.BLUEPRINT_TOO_LARGE);
            return;
        }

        Delivered previous = delivered.get(owner);
        if (previous != null && previous.requestId == intent.getRequestId()
            && BlueprintDigest.matches(previous.digest, intent.getDigest())) {
            // 同一次提交的重发：它已经被交付过了。再交付一次就是"玩家点一下、世界里多出两个投影"。
            // 摘要也要一并相同——客户端重启后请求 id 会从头数，只比 id 会把一次新的提交误判成重发。
            uplink.status(
                player,
                new UploadStatus(
                    intent.getRequestId(), UploadStatus.STATE_DONE, plan.shardCount(), fullBitmap(plan.shardCount())));
            return;
        }

        byte[] cached = cache.find(intent.getDigest());
        if (cached != null && cached.length == intent.getTotalBytes()) {
            if (BlueprintDigest.matches(BlueprintDigest.sha256(cached), intent.getDigest())) {
                dropSession(owner);
                QzArchitect.LOG.info(
                    "Blueprint upload from {} reuses cached content ({} bytes, digest {}): nothing to transfer",
                    owner,
                    Long.valueOf(intent.getTotalBytes()),
                    BlueprintDigest.hex(intent.getDigest()));
                deliver(player, owner, intent, cached);
                return;
            }
            // 内容与摘要对不上：这份缓存已经不是我们写进去的东西了。当未命中处理并丢掉它——
            // "缓存永远不是正确性依赖"这句话只有在读出口也校验一次时才成立。
            QzArchitect.LOG.warn(
                "Discarding a corrupt upload cache entry for digest {}: its content does not match",
                BlueprintDigest.hex(intent.getDigest()));
            cache.discard(intent.getDigest());
        }

        Session existing = sessions.get(owner);
        if (existing != null && BlueprintDigest.matches(existing.digest, intent.getDigest())) {
            if (!existing.sameIdentity(intent)) {
                // 会话身份绑定内容、计划及完整性元数据（§8.2）：同一个摘要声明了两种计划或长度，
                // 两者不可能都对。不能静默沿用旧计划——沿用会让收齐后的 toCreateRequest 抛 IAE，
                // 客户端只等到一句超时。强制重划分必须终止旧计划并使用新身份，不能沿用旧位图。
                QzArchitect.LOG.warn(
                    "Rejected blueprint upload from {}: digest {} was already in flight for {} bytes / {} cells"
                        + " but now declares {} bytes / {} cells",
                    owner,
                    BlueprintDigest.hex(intent.getDigest()),
                    Long.valueOf(existing.totalBytes),
                    Long.valueOf(existing.plan.cellCount()),
                    Long.valueOf(intent.getTotalBytes()),
                    Long.valueOf(plan.cellCount()));
                dropSession(owner);
                uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
                return;
            }
            // 同一份字节的又一次提交（改了位置、或上一次答复没到）：沿用已收进度，只补缺片。
            // 在途计划不可变，片大小配置变化只作用于新会话。
            existing.latest = intent;
            existing.lastActivity = now;
            QzArchitect.LOG.info(
                "Blueprint upload from {} resumed: {} of {} shards already here",
                owner,
                Integer.valueOf(plan.shardCount() - existing.reception.missingShards().length),
                Integer.valueOf(plan.shardCount()));
            status(player, existing, UploadStatus.STATE_NEED_SHARDS);
            return;
        }

        dropSession(owner);
        Session session;
        try {
            session = new Session(
                intent,
                new UploadReception(cache.root(), plan, intent.getTotalBytes(), intent.getHeaderBytes(),
                    intent.getDigest()),
                now);
        } catch (BlueprintFormatException malformedDeclaration) {
            // 声明的计划与字节数自相矛盾（片数的资源成本超出声明预算）：畸形声明，不是存储故障——
            // 两者在玩家那里的处方完全不同，不能混用 SERVER_STORAGE_UNAVAILABLE。
            QzArchitect.LOG.warn(
                "Rejected blueprint upload from {}: its declared plan and byte count are inconsistent: {}",
                owner,
                malformedDeclaration.toString());
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        } catch (IOException failure) {
            // 临时片存储建不起来＝服务端存储不可用（磁盘/目录只读）。与"蓝图无效"在玩家那里的处方
            // 完全不同（错误提示即操作指南），不能混用 MALFORMED_BLUEPRINT。
            QzArchitect.LOG.warn(
                "Could not open a blueprint upload session for {}: {}", owner, failure.toString());
            uplink.reject(player, intent.getRequestId(), Status.SERVER_STORAGE_UNAVAILABLE);
            return;
        }
        sessions.put(owner, session);
        status(player, session, UploadStatus.STATE_NEED_SHARDS);
    }

    /**
     * 收到一片（完整片帧：片头＋完整 cell 边界载荷）。
     *
     * <p><b>没有会话时静默丢弃</b>：片可能来自一次已被超时清掉的旧上传，也可能是可靠通道的重发。
     * 这时候回一条失败会平白打断一次正常上传的收尾——真正要处理"会话没了"的是客户端重发 begin，
     * 而重发本来就是它的既定动作。</p>
     *
     * <p><b>冲突载荷不静默覆盖</b>（§8.2）：同片号不同载荷、片级校验或逐片 CRC 不过，接收会话随即
     * 失败（{@link UploadReception} 契约），按既有失败答复口径（{@code MALFORMED_BLUEPRINT}）回报，
     * 不产出半成品。重复与乱序片可校验接收（重传会重发），不影响会话。</p>
     *
     * @param player 提交者
     * @param shard  分片
     */
    public void acceptShard(P player, ShardFrame shard) {
        if (player == null || shard == null) {
            return;
        }
        expireIdleSessions(System.currentTimeMillis());
        String owner = uplink.ownerOf(player);
        Session session = sessions.get(owner);
        if (session == null) {
            Delivered last = delivered.get(owner);
            if (last != null && BlueprintDigest.matches(last.digest, shard.getDigest())) {
                // 刚交付完同一份内容：这批片来自"答复还在路上"或协商超时后的盲发，不是异常。
                // 命中缓存时它们注定白跑（客户端最多在协商窗口内等 1 秒）——静默丢弃即可。
                return;
            }
            if (missingSessionWarned.add(owner)) {
                QzArchitect.LOG.warn(
                    "Discarding blueprint shards from {}: no upload is in flight"
                        + " (it expired or was never begun); further shards from this player stay silent"
                        + " until the next begin",
                    owner);
            }
            return;
        }
        if (!BlueprintDigest.matches(session.digest, shard.getDigest())) {
            // 摘要不同就是另一份蓝图：混进同一个会话等于把两份内容拼在一起
            QzArchitect.LOG.warn(
                "Discarding a blueprint shard from {}: it belongs to digest {}, not to the upload in flight",
                owner,
                BlueprintDigest.hex(shard.getDigest()));
            return;
        }
        if (shard.getShardIndex() >= session.plan.shardCount() || session.reception.isComplete()) {
            // 越界片是协议错；已收齐后的片是重发的尾巴。两者都不该改动会话缓冲。
            return;
        }
        int missingBefore = session.reception.missingShards().length;
        boolean accepted;
        try {
            accepted = session.reception.accept(shard.getPayload());
        } catch (IOException | RuntimeException malformed) {
            // 片帧本身畸形（片头解析不了）：丢这一片，会话不动——重发的完整片帧会补上它。
            QzArchitect.LOG.warn(
                "Discarding a malformed blueprint shard frame {} from {}",
                Integer.valueOf(shard.getShardIndex()),
                owner,
                malformed);
            return;
        }
        if (!accepted) {
            // 同片号冲突载荷或片级校验失败：会话随即失败（不静默覆盖、不产出半成品），
            // 按既有失败答复口径回报，让客户端结束本次提交。
            QzArchitect.LOG.warn(
                "Blueprint upload from {} failed on shard {}: {}; the session is dropped",
                owner,
                Integer.valueOf(shard.getShardIndex()),
                session.reception.failure());
            long requestId = session.latest.getRequestId();
            dropSession(owner);
            uplink.reject(player, requestId, Status.MALFORMED_BLUEPRINT);
            return;
        }
        // 只在**真的收下了一片**之后续期：否则反复重发同一片就能让一个声明了 2 GiB 的会话永不超时
        if (session.reception.missingShards().length < missingBefore) {
            session.lastActivity = System.currentTimeMillis();
        }
        if (session.reception.isComplete()) {
            finish(player, owner, session);
        }
    }

    /** @return 当前在途上传数（读作用；运维与用例据此观察清理是否发生） */
    public int sessionCount() {
        return sessions.size();
    }

    private void finish(P player, String owner, Session session) {
        CreateIntent intent = session.latest;
        byte[] bytes;
        try {
            // 收齐且整体摘要（header 纳入双方相同口径：sha256(整档)）通过才产出一次；
            // 校验失败不产出半成品蓝图（UploadReception 契约）。
            bytes = session.reception.assemble();
        } catch (IOException | RuntimeException failure) {
            // 字节齐了但内容对不上：片帧已逐片校验过，这不是网络抖动，而是这份内容本身与客户端
            // 声明的摘要不是一回事。只能作废，让客户端重来。
            QzArchitect.LOG.warn(
                "Blueprint upload from {} failed verification (digest {} declared): {}",
                owner,
                BlueprintDigest.hex(intent.getDigest()),
                failure.toString());
            dropSession(owner);
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        }
        dropSession(owner);
        // 缓存写失败只影响"下次要不要再传一遍"，不能影响这一次的创建
        if (!cache.put(intent.getDigest(), bytes)) {
            QzArchitect.LOG.warn(
                "Could not cache the uploaded blueprint {} for reuse; the next submit will transfer it again",
                BlueprintDigest.hex(intent.getDigest()));
        }
        deliver(player, owner, intent, bytes);
    }

    private void deliver(P player, String owner, CreateIntent intent, byte[] bytes) {
        delivered.put(owner, new Delivered(intent.getRequestId(), intent.getDigest(), System.currentTimeMillis()));
        int shardCount = intent.plan().shardCount();
        uplink.status(
            player,
            new UploadStatus(
                intent.getRequestId(), UploadStatus.STATE_DONE, shardCount, fullBitmap(shardCount)));
        uplink.deliver(player, intent.toCreateRequest(bytes));
    }

    private void status(P player, Session session, int state) {
        uplink.status(
            player,
            new UploadStatus(
                session.latest.getRequestId(),
                state,
                session.plan.shardCount(),
                receivedBitmap(session)));
    }

    /** @return 已收片号位图（断点续传的全部依据：客户端只补发其中为 0 的片） */
    private static BitSet receivedBitmap(Session session) {
        BitSet bitmap = new BitSet(session.plan.shardCount());
        bitmap.set(0, session.plan.shardCount());
        for (int missing : session.reception.missingShards()) {
            bitmap.clear(missing);
        }
        return bitmap;
    }

    /** 收敛一个会话：只清它自己拥有的资源（临时片存储），不删库中蓝图、不影响他人租约。 */
    private void dropSession(String owner) {
        Session session = sessions.remove(owner);
        if (session != null) {
            session.close();
        }
    }

    private void expireIdleSessions(long now) {
        Iterator<Map.Entry<String, Session>> entries = sessions.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, Session> entry = entries.next();
            if (now - entry.getValue().lastActivity > SESSION_TIMEOUT_MILLIS) {
                QzArchitect.LOG.warn(
                    "Dropped a stale blueprint upload from {}: no progress for {} ms",
                    entry.getKey(),
                    Long.valueOf(now - entry.getValue().lastActivity));
                entry.getValue().close();
                entries.remove();
            }
        }
        // 交付记忆与上传会话同寿：留得太久会把"玩家真的又提交了一次"误判成重发
        Iterator<Map.Entry<String, Delivered>> past = delivered.entrySet().iterator();
        while (past.hasNext()) {
            if (now - past.next().getValue().at > SESSION_TIMEOUT_MILLIS) {
                past.remove();
            }
        }
    }

    private static BitSet fullBitmap(int shardCount) {
        BitSet bitmap = new BitSet(shardCount);
        bitmap.set(0, shardCount);
        return bitmap;
    }

    private static final class Session {

        private final byte[] digest;
        /** 统一 cell 计划（§8.1）：会话内不可变，强制重划分必须换新身份。 */
        private final ShardPlan plan;
        /** 完整性元数据：会话身份的一部分（§8.2）。 */
        private final long totalBytes;
        private final byte[] headerBytes;
        /** 有界接收会话：片头校验＋逐片 CRC、冲突拒绝、逐片落临时存储、收齐且整体摘要通过才产出一次。 */
        private final UploadReception reception;
        private CreateIntent latest;
        private long lastActivity;

        private Session(CreateIntent first, UploadReception reception, long now) {
            this.digest = first.getDigest();
            this.plan = first.plan();
            this.totalBytes = first.getTotalBytes();
            this.headerBytes = first.getHeaderBytes();
            this.reception = reception;
            this.latest = first;
            this.lastActivity = now;
        }

        /** 会话身份绑定内容、计划及完整性元数据：任一不同即不是同一次会话，不得沿用旧位图。 */
        private boolean sameIdentity(CreateIntent intent) {
            return totalBytes == intent.getTotalBytes()
                && plan.cellCount() == intent.getCellCount()
                && plan.cellsPerShard() == intent.getCellsPerShard()
                && Arrays.equals(headerBytes, intent.getHeaderBytes());
        }

        /** 收敛本会话拥有的资源；close 幂等（UploadReception 契约）。 */
        private void close() {
            try {
                reception.close();
            } catch (IOException | RuntimeException failure) {
                QzArchitect.LOG.warn("Could not clean up a blueprint upload session's temporary store: {}",
                    failure.toString());
            }
        }
    }

    private static final class Delivered {

        private final long requestId;
        private final byte[] digest;
        private final long at;

        private Delivered(long requestId, byte[] digest, long at) {
            this.requestId = requestId;
            this.digest = digest.clone();
            this.at = at;
        }
    }
}
