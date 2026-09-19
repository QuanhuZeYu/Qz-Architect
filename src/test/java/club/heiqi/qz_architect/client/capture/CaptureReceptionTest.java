package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;

public class CaptureReceptionTest {

    /** 会话身份指纹来源：测试只关心「同一蓝图 id 下 header 不同会串片」这条语义，内容任意。 */
    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50 };

    /** 会话身份是服务端生成的蓝图 id（十六进制）；用例用序号造 id，保留「同一 id 即同一会话」的可读性。 */
    private static String id(long value) {
        return String.format("%032x", Long.valueOf(value));
    }

    private static byte[] frameOf(int shardIndex, int shardCount, byte[] payload) {
        return ShardHeader.of(
            shardIndex, shardCount, shardIndex, shardIndex + 1L, payload.length, ShardHeader.crc32(payload))
            .frame(payload);
    }

    @Test
    public void receivedShardsSurviveAReopenAndOnlyMissingOnesRemain() throws Exception {
        Path game = Files.createTempDirectory("qz-reception");
        byte[] first = new byte[] {1, 2, 3};
        byte[] second = new byte[] {4, 5};

        CaptureReception reception = CaptureReception.open(game.toFile(), id(7), 2, HEADER);
        assertTrue(reception.accept(0, frameOf(0, 2, first)));

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(7), 2, HEADER);
        assertTrue(reopened.isReceived(0));
        assertFalse(reopened.isReceived(1));
        assertEquals(1, reopened.receivedCount());
        assertArrayEquals(new int[] {1}, reopened.missingShards());

        reopened.accept(1, frameOf(1, 2, second));
        assertTrue(reopened.isComplete());
        assertArrayEquals(new byte[] {9, 9, 1, 2, 3, 4, 5}, reopened.assemble(new byte[] {9, 9}));
    }

    @Test
    public void aTamperedShardIsRejectedAndNeverStored() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-tampered");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(8), 1, HEADER);
        byte[] frame = frameOf(0, 1, new byte[] {1, 2, 3});
        frame[frame.length - 1] ^= 0x7F;
        try {
            reception.accept(0, frame);
            fail("篡改过的片必须被拒绝");
        } catch (BlueprintFormatException expected) {
            assertEquals("片校验失败不得落盘", 0, reception.receivedCount());
        }
    }

    @Test
    public void aDuplicateShardIsReportedAsNotNew() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-duplicate");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(9), 2, HEADER);
        byte[] frame = frameOf(0, 2, new byte[] {1});
        assertTrue(reception.accept(0, frame));
        assertFalse(reception.accept(0, frame));
        assertEquals(1, reception.receivedCount());
    }

    @Test
    public void aShardWhoseHeaderDoesNotMatchTheRequestedIndexIsRejected() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-mismatch");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(10), 2, HEADER);
        try {
            reception.accept(1, frameOf(0, 2, new byte[] {1}));
            fail("片头片号与请求片号不一致必须被拒绝");
        } catch (BlueprintFormatException expected) {
            assertEquals(0, reception.receivedCount());
        }
    }

    @Test
    public void aMalformedStoredShardIsDroppedOnReopen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-malformed");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(11), 2, HEADER);
        reception.accept(0, frameOf(0, 2, new byte[] {1, 2, 3}));
        Path stored = reception.directory().resolve("shard-0.bin");
        byte[] truncated = new byte[] {1, 2, 3};
        Files.write(stored, truncated);

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(11), 2, HEADER);
        assertEquals("坏片必须在接管阶段被丢弃", 0, reopened.receivedCount());
        assertFalse(Files.exists(stored));
    }

    @Test
    public void assembleRefusesAnIncompleteReception() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-incomplete");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(12), 2, HEADER);
        reception.accept(0, frameOf(0, 2, new byte[] {1}));
        try {
            reception.assemble(new byte[] {0});
            fail("未到齐不得拼接");
        } catch (IllegalStateException expected) {
            assertEquals(1, reception.receivedCount());
        }
    }

    @Test
    public void discardRemovesTheWholeSessionDirectory() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-discard");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(13), 1, HEADER);
        reception.accept(0, frameOf(0, 1, new byte[] {1}));
        Path directory = reception.directory();
        assertTrue(Files.isDirectory(directory));
        reception.discard();
        assertFalse("丢弃必须整目录删除，不产出半成品", Files.exists(directory));
    }

    @Test
    public void aFreshSessionDirectoryIsCreatedOnOpen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-fresh");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(14), 3, HEADER);
        assertTrue(Files.isDirectory(reception.directory()));
        assertEquals(3, reception.shardCount());
        assertArrayEquals(new int[] {0, 1, 2}, reception.missingShards());
    }

    /**
     * 同 requestId 但不同 header（不同捕获）必须丢弃旧会话，不得串片（第 66 路 R66-I1）。
     *
     * <p>客户端重启后 {@code nextRequestId} 从头开始，若不校验会话身份，上一次会话遗留的片会被静默采纳，
     * 拼出「旧片 + 新片」的混合字节。</p>
     */
    @Test
    public void aSessionWhoseHeaderFingerprintDiffersIsDiscarded() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-fingerprint");
        CaptureReception first = CaptureReception.open(game.toFile(), id(51), 1, HEADER);
        first.accept(0, frameOf(0, 1, new byte[] {1, 2, 3}));
        assertEquals(1, first.receivedCount());

        byte[] otherHeader = new byte[] {0x51, 0x5A, 0x42, 0x51};
        CaptureReception second = CaptureReception.open(game.toFile(), id(51), 1, otherHeader);
        assertEquals("同 id 不同 header 必须重收，不得采纳旧片", 0, second.receivedCount());
        assertFalse(second.isComplete());
    }

    /** 同 id 同 header 才续收（指纹相符时保留已落盘的片）。 */
    @Test
    public void aSessionWhoseHeaderFingerprintMatchesResumes() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-fingerprint-match");
        CaptureReception first = CaptureReception.open(game.toFile(), id(52), 2, HEADER);
        first.accept(0, frameOf(0, 2, new byte[] {7}));

        CaptureReception resumed = CaptureReception.open(game.toFile(), id(52), 2, HEADER);
        assertTrue(resumed.isReceived(0));
        assertArrayEquals(new int[] {1}, resumed.missingShards());
    }

    /**
     * <b>指纹文件缺失按「不符」处理</b>（第 68 路 O1：该分支此前无用例，变异存活）。
     *
     * <p>旧版本残留 / 被手工清理过的会话目录里可能只剩片文件。若把「指纹文件不存在」当成相符，
     * {@code restore} 就会把上一次捕获的片当成本次的片——正是第 68 路 F1 的串片路径。本条删掉指纹文件后
     * 重开：进度必须归零、旧片必须被清掉、指纹必须重写。</p>
     */
    @Test
    public void aSessionWithoutAFingerprintFileIsNotResumed() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-missing-fingerprint");
        CaptureReception first = CaptureReception.open(game.toFile(), id(53), 2, HEADER);
        first.accept(0, frameOf(0, 2, new byte[] {1, 2, 3}));
        Path storedShard = first.directory().resolve("shard-0.bin");
        Path fingerprint = first.directory().resolve("session.meta");
        Files.delete(fingerprint);

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(53), 2, HEADER);

        assertEquals("指纹文件缺失必须按不符处理，不得采纳旧片", 0, reopened.receivedCount());
        assertFalse(reopened.isComplete());
        assertFalse("旧片必须被清掉", Files.exists(storedShard));
        assertTrue("指纹必须重写", Files.exists(fingerprint));
    }

    /**
     * 非规范名不得被当成「已收到的片」（第 65 路 R65-I2 的实际缺陷）。
     *
     * <p>{@code Integer.parseInt} 接受前导零与正号，于是 {@code shard-00.bin} 会被判成片 0、会话被判
     * 「已到齐」，而 {@code assemble} 读的是规范名 {@code shard-0.bin} —— 结果是
     * {@code isComplete()==true} 却 {@code NoSuchFileException}。修复后只认规范名，且非规范名文件被清掉。</p>
     */
    @Test
    public void aNonCanonicalShardFileNameIsNotTreatedAsReceived() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-noncanonical");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(41), 1, HEADER);
        Path nonCanonical = reception.directory().resolve("shard-00.bin");
        Files.write(nonCanonical, frameOf(0, 1, new byte[] {7}));

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(41), 1, HEADER);
        assertFalse("非规范名不得被当成已收到的片", reopened.isReceived(0));
        assertFalse("不得因此误判到齐", reopened.isComplete());
        assertFalse("非规范名文件必须被清掉", Files.exists(nonCanonical));
    }

    /** 篡改过的暂存片必须在拼接前被 CRC 复核拦下（第 65 路 R65-I2 的 M11 防线）。 */
    @Test
    public void aTamperedStoredShardIsRejectedOnAssemble() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-tampered-assemble");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(42), 1, HEADER);
        reception.accept(0, frameOf(0, 1, new byte[] {1, 2, 3}));
        Path stored = reception.directory().resolve("shard-0.bin");
        byte[] tampered = Files.readAllBytes(stored);
        tampered[tampered.length - 1] ^= 0x7F;
        Files.write(stored, tampered);

        try {
            reception.assemble(new byte[] {9});
            fail("篡改过的暂存片必须在拼接前被拒");
        } catch (BlueprintFormatException expected) {
            // CRC 复核拦下：调用方据此整目录丢弃，绝不交付半成品
        }
    }

    /** 片头片数与本次会话不符的暂存片，必须在接管阶段被丢弃（第 65 路 R65-I2 的 M10 防线）。 */
    @Test
    public void aForeignShardCountStoredShardIsDroppedOnReopen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-foreign-count");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(43), 1, HEADER);
        Path foreign = reception.directory().resolve("shard-0.bin");
        Files.write(foreign, frameOf(0, 2, new byte[] {1}));

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(43), 1, HEADER);
        assertEquals("片数与本次会话不符的片必须被丢弃", 0, reopened.receivedCount());
        assertFalse(Files.exists(foreign));
    }

    /** 越界片号的暂存片必须在接管阶段被丢弃（第 65 路 R65-I2 的 M24 防线）。 */
    @Test
    public void anOutOfRangeStoredShardIsDroppedOnReopen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-out-of-range");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(44), 1, HEADER);
        Path outOfRange = reception.directory().resolve("shard-9.bin");
        Files.write(outOfRange, frameOf(9, 10, new byte[] {1}));

        CaptureReception reopened = CaptureReception.open(game.toFile(), id(44), 1, HEADER);
        assertEquals(0, reopened.receivedCount());
        assertFalse("越界片不得长期残留", Files.exists(outOfRange));
    }

    /**
     * <b>同名不同内容的片不得当成重复片</b>（第 68 路 F1 的同源路径）。
     *
     * <p>旧实现只判「文件存在」就忽略新帧：上一次捕获的残留（清理失败）或损坏件会被一直保留，
     * {@code assemble} 于是拼出旧载荷——整体摘要能把它拦成「失败」，但那是失败，不是正确。
     * 本条不依赖平台的删除语义，直接构造同名不同内容的暂存件。</p>
     */
    @Test
    public void aStaleShardFileWithDifferentContentIsReplacedInsteadOfBeingTreatedAsADuplicate() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-stale-shard");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(61), 1, HEADER);
        Files.write(reception.directory().resolve("shard-0.bin"), frameOf(0, 1, new byte[] { 9, 9 }));
        byte[] fresh = frameOf(0, 1, new byte[] { 1, 2, 3 });

        assertTrue("内容不同的同名帧必须按新片写入", reception.accept(0, fresh));
        assertArrayEquals(
            "拼接结果必须是 header + 新片载荷，而不是残留载荷",
            new byte[] { 0x51, 0x5A, 0x42, 0x50, 1, 2, 3 },
            reception.assemble(HEADER));
    }

    /**
     * <b>指纹不符且清不掉时必须明确失败</b>（第 68 路 F1 实测 {@code ADOPTED_STALE_SHARD}）。
     *
     * <p>平台前提用探测而非平台名：本用例需要「只读文件删不掉」。Windows 的 {@code DeleteFile} 对
     * 只读文件返回 ACCESS_DENIED（满足）；POSIX 上只读文件在可写目录里仍可删除（探测失败即跳过，
     * 不把平台差异伪装成通过）。</p>
     */
    @Test
    public void aStaleSessionThatCannotBeClearedFailsInsteadOfBeingAdopted() throws Exception {
        Path probe = Files.createTempDirectory("qz-reception-probe").resolve("probe.bin");
        Files.write(probe, new byte[] { 1 });
        probe.toFile().setReadOnly();
        boolean undeletable;
        try {
            Files.delete(probe);
            undeletable = false;
        } catch (IOException blocked) {
            undeletable = true;
        }
        assumeTrue("本平台只读文件可删除，构造不出「清理失败」", undeletable);

        Path game = Files.createTempDirectory("qz-reception-unclearable");
        CaptureReception stale = CaptureReception.open(game.toFile(), id(62), 1, HEADER);
        stale.accept(0, frameOf(0, 1, new byte[] { 7 }));
        Path fingerprint = stale.directory().resolve("session.meta");
        Files.write(fingerprint, new byte[] { 0x00, 0x01 });
        fingerprint.toFile().setReadOnly();
        stale.directory().resolve("shard-0.bin").toFile().setReadOnly();

        try {
            CaptureReception.open(game.toFile(), id(62), 1, new byte[] { 0x51, 0x5A, 0x42, 0x51 });
            fail("旧会话清不掉时必须失败，而不是接管它的片");
        } catch (IOException expected) {
            // 期望：明确失败，由调用方按捕获失败提示玩家
        }
    }

    /**
     * <b>清不掉的残留目录必须让 open 响亮失败</b>（第 68 路 F1 的判据；第 69 路 O1 的承重缺口）。
     *
     * <p>上一批那条用例走的是「只读文件删不掉」，在 Windows 上异常点落在指纹写入之前，因此无法区分
     * 「删除失败即失败」与「尽力而为删除」——变异实测存活。本条的残留现场是<b>非空子目录</b>：浅删除
     * 删不掉它，任何平台都一样；尽力而为的实现会静默接管这个会话。</p>
     */
    @Test
    public void aStaleSessionWhoseLeftoversCannotBeDeletedFailsInsteadOfBeingAdopted() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-leftover");
        CaptureReception stale = CaptureReception.open(game.toFile(), id(63), 1, HEADER);
        stale.accept(0, frameOf(0, 1, new byte[] { 7 }));
        Path nested = Files.createDirectories(stale.directory().resolve("leftover"));
        Files.write(nested.resolve("keep.bin"), new byte[] { 1 });

        try {
            CaptureReception.open(game.toFile(), id(63), 1, new byte[] { 0x51, 0x5A, 0x42, 0x51 });
            fail("残留清不掉时必须失败，而不是接管旧会话的片");
        } catch (IOException expected) {
            // 期望：明确失败，由调用方按捕获失败提示玩家
        }
    }

    @Test
    public void pruneRemovesOnlySessionsOlderThanTheRetentionWindow() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune");
        CaptureReception fresh = CaptureReception.open(game.toFile(), id(31), 1, HEADER);
        fresh.accept(0, frameOf(0, 1, new byte[] {1}));
        CaptureReception stale = CaptureReception.open(game.toFile(), id(32), 1, HEADER);

        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(
            stale.directory(), java.nio.file.attribute.FileTime.fromMillis(now - 1_000L));
        Files.setLastModifiedTime(fresh.directory(), java.nio.file.attribute.FileTime.fromMillis(now));

        int removed = CaptureReception.prune(game.toFile(), 500L, now);

        assertEquals("只清理超过保留窗口的会话", 1, removed);
        assertFalse(Files.exists(stale.directory()));
        assertTrue("窗口内的会话必须保留（同一蓝图 id 可续收）", Files.isDirectory(fresh.directory()));
        assertTrue(fresh.isReceived(0));
    }

    /**
     * <b>过期的外来条目不得被当成会话清理</b>（第 67 路 R67-I1）。
     *
     * <p>旧用例写的外来条目是「刚创建」的，靠 mtime 门槛就被保留，于是「只判前缀」的宽判据照样全绿；
     * 本条把外来目录/文件与暂存根都设成过期，判据才真正承重——真实后果是
     * {@code capture-pending/user-backup/important.dat} 被递归删除。</p>
     */
    @Test
    public void pruneLeavesExpiredForeignEntriesAlone() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune-foreign");
        long now = System.currentTimeMillis();
        Path root = game.resolve("qz_architect").resolve("capture-pending");
        Path foreignDirectory = root.resolve("user-backup");
        Files.createDirectories(foreignDirectory);
        Files.write(foreignDirectory.resolve("important.dat"), new byte[] {1, 2, 3});
        Path notes = root.resolve("notes.txt");
        Files.write(notes, new byte[] {4});

        java.nio.file.attribute.FileTime stale =
            java.nio.file.attribute.FileTime.fromMillis(now - 100_000L);
        Files.setLastModifiedTime(foreignDirectory, stale);
        Files.setLastModifiedTime(notes, stale);
        Files.setLastModifiedTime(root, stale);

        int removed = CaptureReception.prune(game.toFile(), 500L, now);

        assertEquals("过期的外来条目不得被当成会话清理", 0, removed);
        assertTrue("外来目录必须原样保留", Files.exists(foreignDirectory.resolve("important.dat")));
        assertTrue("外来文件必须原样保留", Files.exists(notes));
    }

    /**
     * 负保留窗口按 0 处理：早于 {@code now} 的会话全部清理（第 67 路 R67-I2 姊妹条）。
     *
     * <p><b>口径如实声明</b>：{@code Math.max(0L, retentionMillis)} 这道夹取本身<b>本批用例不可区分</b>——
     * 去掉它后 threshold 变成 {@code now + |r|}，对 mtime 落在 now 之前的会话结果相同（第 67 路处置批实测：
     * M41 变异存活）。<b>它不是等价变异</b>：mtime 落在 {@code [now, now + |r|)} 的会话会被误删（第 68 路 O5
     * 给出探针反例）。本条钉的是可观察行为（负窗口 = 清理一切过期会话），不是那道夹取。</p>
     */
    @Test
    public void pruneTreatsANegativeRetentionAsZero() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune-negative");
        long now = System.currentTimeMillis();
        CaptureReception stale = CaptureReception.open(game.toFile(), id(61), 1, HEADER);
        Files.setLastModifiedTime(
            stale.directory(), java.nio.file.attribute.FileTime.fromMillis(now - 10L));

        int removed = CaptureReception.prune(game.toFile(), -5L, now);

        assertEquals("负保留窗口按 0 处理", 1, removed);
        assertFalse(Files.exists(stale.directory()));
    }

    @Test
    public void pruneIgnoresForeignEntriesAndAMissingRoot() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune-empty");
        long now = System.currentTimeMillis();
        assertEquals("没有暂存根目录时清理数为 0", 0, CaptureReception.prune(game.toFile(), 1L, now));

        Path root = game.resolve("qz_architect").resolve("capture-pending");
        Files.createDirectories(root);
        Files.write(root.resolve("not-a-session.txt"), new byte[] {1});
        assertEquals("非会话条目不得被当成会话清理", 0, CaptureReception.prune(game.toFile(), 1L, now));
        assertTrue("外来文件必须原样保留", Files.exists(root.resolve("not-a-session.txt")));
    }

    /**
     * <b>蓝图 id 是会话身份，不是可以随手拼进路径的文本</b>（批次 149）。
     *
     * <p>id 来自服务端元数据（跨网络的不透明文本），却直接参与目录名拼接：含 {@code /}、{@code ..} 或
     * 非十六进制字符的 id 必须当场拒绝，否则暂存会被写到游戏目录之外。</p>
     */
    /**
     * <b>判据退化防线</b>：会话名必须整体是十六进制。
     *
     * <p>只判前缀（{@code capture-}）会让 {@code capture-not-hex-at-all}、{@code capture-}、带后缀的外来目录
     * 一起被过期清理掉——那等于「往 {@code capture-pending/} 里放东西就可能被删」（第 67 路 R67-I1 同族）。
     * 第 72 路 F72-I2 实测该退化全仓 0 红，故这里把判据钉死。</p>
     */
    @Test
    public void pruneLeavesNonHexadecimalSessionsAlone() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune-nonhex");
        Path pending = Files.createDirectories(game.resolve("qz_architect/capture-pending"));
        Path foreign = Files.createDirectories(pending.resolve("capture-not-hex-at-all"));
        Path emptyIdentity = Files.createDirectories(pending.resolve("capture-"));
        Path suffixed = Files.createDirectories(pending.resolve("capture-0123-user-backup"));
        Path session = Files.createDirectories(pending.resolve("capture-" + id(9)));
        long expired = System.currentTimeMillis() - 10_000L;
        for (Path candidate : new Path[] { foreign, emptyIdentity, suffixed, session }) {
            Files.setLastModifiedTime(candidate, FileTime.fromMillis(expired));
        }

        int removed = CaptureReception.prune(game.toFile(), 500L, System.currentTimeMillis());

        assertEquals("只有十六进制身份会被清理", 1, removed);
        assertTrue("非十六进制条目必须留下", Files.exists(foreign));
        assertTrue("空身份必须留下", Files.exists(emptyIdentity));
        assertTrue("带后缀的外来目录必须留下", Files.exists(suffixed));
        assertFalse("真会话必须被清掉", Files.exists(session));
    }

    @Test
    public void anInvalidBlueprintIdIsRejected() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-bad-id");
        assertThrows(IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), "../escape", 1, HEADER));
        assertThrows(IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), id(7) + "/../x", 1, HEADER));
        assertThrows(IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), "not-hex", 1, HEADER));
        assertThrows(IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), "", 1, HEADER));
        assertThrows(IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), null, 1, HEADER));
        // Character.digit 会接受全角与 Arabic-Indic 数字，判据必须是严格 ASCII（第 72 路 F72-O2 探针）。
        assertThrows("全角数字不是十六进制",
            IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), "ＡＢ", 1, HEADER));
        // 无上界时超长 id 会被拼成超长目录名，落到 FileSystemException（第 72 路 F72-O3 探针）。
        String tooLong = new String(new char[CaptureReception.MAX_BLUEPRINT_ID_LENGTH + 1]).replace('\0', 'a');
        assertThrows("超长 id 必须当场拒绝，而不是拼成目录名",
            IllegalArgumentException.class,
            () -> CaptureReception.open(game.toFile(), tooLong, 1, HEADER));
    }

    /**
     * <b>不同蓝图 id 各自一份暂存，同一 id 的不同写法落到同一份</b>（不变量 I2：同一 id 的多次下载不互相
     * 污染，且可中断续传）。
     */
    @Test
    public void stagingSessionsAreKeyedByBlueprintId() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-two-ids");
        // id 必须含字母：全数字 id 下 toUpperCase 是恒等变换，大小写归一根本没有被行使
        // （第 72 路 F72-I1 实测：原用例的 id(71)=…0047 让删掉 toLowerCase 的变异全仓 0 红）。
        String upper = "ABCDEF0123456789ABCDEF0123456789";
        String lower = upper.toLowerCase(java.util.Locale.ROOT);
        CaptureReception first = CaptureReception.open(game.toFile(), upper, 2, HEADER);
        CaptureReception other = CaptureReception.open(game.toFile(), id(72), 2, HEADER);

        // 断言目录名字符串而不是 Path.equals：Windows 上 Path.equals 忽略大小写，换含字母 id 也钉不住。
        assertEquals("暂存目录名必须是归一化后的小写身份", "capture-" + lower,
            first.directory().getFileName().toString());
        assertNotEquals("不同蓝图 id 必须各自一份暂存", first.directory(), other.directory());
        first.accept(0, frameOf(0, 2, new byte[] {0x01}));
        assertTrue("片只落在自己的会话里", first.isReceived(0));
        assertFalse("另一个会话不受影响", other.isReceived(0));
        assertEquals("另一个会话仍是全缺", 2, other.missingShards().length);

        CaptureReception sameId = CaptureReception.open(game.toFile(), lower, 2, HEADER);
        assertEquals("同一 id 的不同大小写写法必须落到同一份暂存", "capture-" + lower,
            sameId.directory().getFileName().toString());
        assertTrue("大小写不改身份，已收片仍在", sameId.isReceived(0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNonPositiveShardCountIsRejected() throws IOException {
        Path game = Files.createTempDirectory("qz-reception-zero");
        CaptureReception.open(game.toFile(), id(15), 0, HEADER);
    }
}
