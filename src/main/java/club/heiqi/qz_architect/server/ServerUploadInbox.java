package club.heiqi.qz_architect.server;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.UploadAssembler;
import club.heiqi.qz_architect.blueprint.transfer.UploadContentCache;
import club.heiqi.qz_architect.blueprint.transfer.UploadPlan;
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
 * <p><b>声明值不换取分配</b>：begin 声明的字节数只用于两处——与业务限额比一次、与已收片数核对；
 * 真正的内存占用严格等于对端送来的字节（见 {@link UploadAssembler}）。一个 begin 帧加一个合法片
 * 撬不动任何大分配。</p>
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
        UploadPlan plan = intent.plan();

        // 拼接结果只能是单块连续内存，只能寻址到 int：按业务结论当场拒绝，
        // 而不是等收齐拼接时才炸——那时客户端已经白传了整份字节。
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
            && Arrays.equals(previous.digest, intent.getDigest())) {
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
            if (MessageDigest.isEqual(BlueprintDigest.sha256(cached), intent.getDigest())) {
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
        if (existing != null && Arrays.equals(existing.digest, intent.getDigest())) {
            if (existing.plan.totalBytes() != intent.getTotalBytes()) {
                // 同一个摘要声明了两种长度：两者不可能都对。不能静默沿用旧规划——
                // 沿用会让收齐后的 toCreateRequest 抛 IAE，客户端只等到一句超时。
                QzArchitect.LOG.warn(
                    "Rejected blueprint upload from {}: digest {} was already in flight for {} bytes but now declares {}",
                    owner,
                    BlueprintDigest.hex(intent.getDigest()),
                    Long.valueOf(existing.plan.totalBytes()),
                    Long.valueOf(intent.getTotalBytes()));
                dropSession(owner);
                uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
                return;
            }
            // 同一份字节的又一次提交（改了位置、或上一次答复没到）：沿用已收进度，只补缺片。
            existing.latest = intent;
            existing.lastActivity = now;
            QzArchitect.LOG.info(
                "Blueprint upload from {} resumed: {} of {} shards already here",
                owner,
                Integer.valueOf(existing.assembler.receivedShards()),
                Integer.valueOf(plan.shardCount()));
            status(player, existing, UploadStatus.STATE_NEED_SHARDS);
            return;
        }

        dropSession(owner);
        sessions.put(owner, new Session(intent.getDigest(), plan, UploadAssembler.forPlan(plan), intent, now));
        status(player, sessions.get(owner), UploadStatus.STATE_NEED_SHARDS);
    }

    /**
     * 收到一片字节。
     *
     * <p><b>没有会话时静默丢弃</b>：片可能来自一次已被超时清掉的旧上传，也可能是可靠通道的重发。
     * 这时候回一条失败会平白打断一次正常上传的收尾——真正要处理"会话没了"的是客户端重发 begin，
     * 而重发本来就是它的既定动作。</p>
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
            if (last != null && Arrays.equals(last.digest, shard.getDigest())) {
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
        if (!Arrays.equals(session.digest, shard.getDigest())) {
            // 摘要不同就是另一份蓝图：混进同一个缓冲等于把两份内容拼在一起
            QzArchitect.LOG.warn(
                "Discarding a blueprint shard from {}: it belongs to digest {}, not to the upload in flight",
                owner,
                BlueprintDigest.hex(shard.getDigest()));
            return;
        }
        if (shard.getShardIndex() >= session.plan.shardCount() || session.assembler.isComplete()) {
            // 越界片是协议错；已收齐后的片是重发的尾巴。两者都不该改动缓冲。
            return;
        }
        try {
            session.assembler.accept(shard.getShardIndex(), shard.getPayload());
        } catch (IllegalArgumentException malformed) {
            QzArchitect.LOG.warn(
                "Discarding blueprint shard {} from {}: its length does not match the upload plan",
                Integer.valueOf(shard.getShardIndex()),
                owner,
                malformed);
            return;
        }
        // 只在**真的收下了一片**之后续期：否则反复重发同一片就能让一个声明了 2 GiB 的会话永不超时
        session.lastActivity = System.currentTimeMillis();
        if (session.assembler.isComplete()) {
            finish(player, owner, session);
        }
    }

    /** @return 当前在途上传数（读作用；运维与用例据此观察清理是否发生） */
    public int sessionCount() {
        return sessions.size();
    }

    private void finish(P player, String owner, Session session) {
        CreateIntent intent = session.latest;
        byte[] bytes = session.assembler.assemble();
        dropSession(owner);
        if (!MessageDigest.isEqual(BlueprintDigest.sha256(bytes), intent.getDigest())) {
            // 字节齐了但内容对不上：片数与片长都已按声明核对过，这不是网络抖动，而是这份内容本身
            // 与客户端声明的摘要不是一回事。只能作废，让客户端重来。
            QzArchitect.LOG.warn(
                "Blueprint upload from {} failed verification: {} bytes received, digest {} declared, {} computed",
                owner,
                Integer.valueOf(bytes.length),
                BlueprintDigest.hex(intent.getDigest()),
                BlueprintDigest.hex(BlueprintDigest.sha256(bytes)));
            uplink.reject(player, intent.getRequestId(), Status.MALFORMED_BLUEPRINT);
            return;
        }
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
                session.assembler.receivedBitmap()));
    }

    private void dropSession(String owner) {
        sessions.remove(owner);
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
        private final UploadPlan plan;
        private final UploadAssembler assembler;
        private CreateIntent latest;
        private long lastActivity;

        private Session(
            byte[] digest, UploadPlan plan, UploadAssembler assembler, CreateIntent latest, long now) {
            this.digest = digest.clone();
            this.plan = plan;
            this.assembler = assembler;
            this.latest = latest;
            this.lastActivity = now;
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
