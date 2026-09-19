package club.heiqi.qz_architect.blueprint.library;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/**
 * 服务端蓝图库的纯逻辑用例（批次 145；批次 148 补「存得下就拼得回」与权限化读取面）。
 *
 * <p><b>核心判据是「库里有 = 下载得下来」</b>：逐片帧从库读回必须与生成期逐字节一致，且
 * {@code header + 各片载荷} 的整份摘要必须等于 meta 里记下的摘要——库是下载的唯一内容真源，它一旦错位
 * （或 header 没落盘），玩家拿到的就是坏档案或根本拼不出档案，而这类错误在「只测元数据」的用例里看不出来。</p>
 */
public class BlueprintLibraryTest {

    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50 };

    private static BlueprintMetadata metadata(String id, String name, String owner, Visibility visibility) {
        return new BlueprintMetadata(id, name, owner, "玩家-" + owner, 1000L, visibility,
            new BlueprintMetadata.Bounds(0, 10L, 64L, 20L, 13L, 67L, 23L, 1L, 2L, 3L));
    }

    private static ShardStore store(Path directory, long cellCount, int cellsPerShard) throws Exception {
        ShardPlan plan = ShardPlan.of(cellCount, cellsPerShard);
        ShardStore shards = ShardStore.create(directory, plan, HEADER);
        for (long cell = 0; cell < cellCount; cell++) {
            shards.appendCell(cell, cellBytes(cell));
        }
        shards.complete();
        return shards;
    }

    private static void storeEntry(BlueprintLibrary library, Path staging, String id, String owner, Visibility visibility)
        throws Exception {
        ShardStore shards = store(staging, 2L, 1);
        try {
            library.store(metadata(id, id, owner, visibility), shards);
        } finally {
            shards.close();
        }
    }

    /** 变长 cell：片载荷长度不等，才能暴露「按固定长度切」这类错位。 */
    private static byte[] cellBytes(long cell) {
        byte[] bytes = new byte[3 + (int) (cell % 4)];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) (cell * 31 + index);
        }
        return bytes;
    }

    @Test
    public void aStoredBlueprintIsReadableShardByShardAfterReopen() throws Exception {
        Path root = Files.createTempDirectory("qz-library");
        Path staging = Files.createTempDirectory("qz-library-staging");
        ShardStore shards = store(staging, 5L, 2);
        byte[][] frames = new byte[shards.shardCount()][];
        for (int shard = 0; shard < frames.length; shard++) {
            frames[shard] = shards.readShardFrame(shard);
        }

        BlueprintEntry stored = BlueprintLibrary.open(root)
            .store(metadata("bp-1", "测试塔", "owner-a", Visibility.PRIVATE), shards);
        shards.close();

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        BlueprintEntry found = reopened.findVisible("bp-1", ownerA);
        assertNotNull("入库的蓝图必须能被重建的索引找到", found);
        assertEquals("5 cell / 每片 2 ⇒ 3 片", 3, found.shardCount());
        assertEquals(stored.digest(), found.digest());
        assertEquals(stored.contentBytes(), found.contentBytes());
        assertEquals("测试塔", found.metadata().name());
        assertEquals("owner-a", found.metadata().ownerId());
        assertEquals(1000L, found.metadata().createdAt());
        assertEquals(Visibility.PRIVATE, found.metadata().visibility());
        assertEquals("几何必须随元数据往返", 10L, found.metadata().bounds().minX());
        assertEquals(3L, found.metadata().bounds().originZ());
        assertEquals(1, reopened.list().size());
        assertArrayEquals("header 必须原样落盘往返（下载侧靠它拼档案）", HEADER, found.headerBytes());
        MessageDigest overall = MessageDigest.getInstance("SHA-256");
        overall.update(found.headerBytes());
        for (int shard = 0; shard < frames.length; shard++) {
            byte[] fromLibrary = reopened.readShardFrame("bp-1", shard, ownerA);
            assertArrayEquals("入库后逐片帧必须与源逐字节一致", frames[shard], fromLibrary);
            overall.update(ShardHeader.payloadOf(fromLibrary));
        }
        assertEquals("库里的 header + 片必须还原出整份摘要（「库里有」等于「下载得下来」）",
            found.digest(), hex(overall.digest()));
        assertNull("未知 id 不得读到片", reopened.readShardFrame("missing", 0, ownerA));
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }

    @Test
    public void visibilityChangesSurviveAReopen() throws Exception {
        Path root = Files.createTempDirectory("qz-library-visibility");
        Path staging = Files.createTempDirectory("qz-library-visibility-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "bp-2", "owner-a", Visibility.PRIVATE);

        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        assertEquals("未知 id 切换可见性按不存在回答", VisibilityChange.NOT_FOUND,
            library.setVisibility("missing", Visibility.PUBLIC, ownerA));
        assertEquals(VisibilityChange.CHANGED, library.setVisibility("bp-2", Visibility.PUBLIC, ownerA));

        assertEquals(Visibility.PUBLIC,
            BlueprintLibrary.open(root).findVisible("bp-2", ownerA).metadata().visibility());
    }

    /** 权限四条硬语义：创建者全见、他人只见公开、服主与 OP 不受限、非创建者不得改他人公开状态。 */
    @Test
    public void accessFollowsTheRuling() throws Exception {
        Path root = Files.createTempDirectory("qz-library-access");
        Path staging = Files.createTempDirectory("qz-library-access-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "own-private", "owner-a", Visibility.PRIVATE);
        storeEntry(library, staging, "own-public", "owner-a", Visibility.PUBLIC);
        storeEntry(library, staging, "other-private", "owner-b", Visibility.PRIVATE);

        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        BlueprintAccess.Viewer ownerB = new BlueprintAccess.Viewer("owner-b", false, false);
        BlueprintAccess.Viewer operator = new BlueprintAccess.Viewer("owner-b", false, true);
        BlueprintAccess.Viewer serverOwner = new BlueprintAccess.Viewer("owner-b", true, false);

        assertEquals("创建者看到自己的两份 + 公开的一份", 2, library.visible(ownerA).size());
        assertEquals("他人看到公开的一份 + 自己的一份", 2, library.visible(ownerB).size());
        assertEquals("OP 不受限", 3, library.visible(operator).size());
        assertEquals("服主不受限", 3, library.visible(serverOwner).size());
        assertTrue(BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerA));
        assertFalse("非创建者不得改他人蓝图的公开状态",
            BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerB));
        assertTrue("OP 可改任意蓝图", BlueprintAccess.canChangeVisibility(library.find("other-private"), operator));

        // 权限化读取面：不可见按「不存在」回答，不给存在性探测接口
        assertNull("不可见蓝图按不存在回答", library.findVisible("other-private", ownerA));
        assertNull("不可见的蓝图不得读到片", library.readShardFrame("other-private", 0, ownerA));
        assertNull("特权角色拿到 null 只可能是真不存在", library.findVisible("missing", serverOwner));
        assertNotNull("公开蓝图对所有连接者可见", library.findVisible("own-public", ownerB));
        assertNotNull("OP 可读任意蓝图", library.findVisible("other-private", operator));

        // 可见性切换的三值结果（拒绝语义显式，且「不可见」不泄露存在性）
        assertEquals("看得见但不是自己的：明确拒绝", VisibilityChange.FORBIDDEN,
            library.setVisibility("own-public", Visibility.PRIVATE, ownerB));
        assertEquals("看不见的蓝图按不存在回答（不泄露存在性）", VisibilityChange.NOT_FOUND,
            library.setVisibility("own-private", Visibility.PUBLIC, ownerB));
        assertEquals("服主可改任意蓝图", VisibilityChange.CHANGED,
            library.setVisibility("other-private", Visibility.PUBLIC, serverOwner));
        assertNotNull("特权角色改成公开后，他人即可见", library.findVisible("other-private", ownerA));
        assertEquals("可见不等于可改：他人仍无切换权", VisibilityChange.FORBIDDEN,
            library.setVisibility("other-private", Visibility.PRIVATE, ownerA));
    }

    @Test
    public void aCorruptedEntryIsSkippedInsteadOfBreakingTheLibrary() throws Exception {
        Path root = Files.createTempDirectory("qz-library-corrupted");
        Path staging = Files.createTempDirectory("qz-library-corrupted-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "healthy", "owner-a", Visibility.PUBLIC);

        Path broken = Files.createDirectories(root.resolve("broken"));
        Files.write(broken.resolve("meta"), "name=缺 id\nvisibility=PUBLIC\n".getBytes(StandardCharsets.UTF_8));

        // 少 header 的条目拼不回档案：必须按畸形条目跳过，不能让「库里有」变成「下载不下来」
        storeEntry(BlueprintLibrary.open(root), staging, "headerless", "owner-a", Visibility.PUBLIC);
        Path headerlessMeta = root.resolve("headerless").resolve("meta");
        StringBuilder stripped = new StringBuilder();
        for (String line : Files.readAllLines(headerlessMeta, StandardCharsets.UTF_8)) {
            if (!line.startsWith("header=")) {
                stripped.append(line).append('\n');
            }
        }
        Files.write(headerlessMeta, stripped.toString().getBytes(StandardCharsets.UTF_8));

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        assertEquals("畸形条目被跳过，健康条目照常可读", 1, reopened.size());
        assertNotNull(reopened.find("healthy"));
        assertNull(reopened.find("broken"));
        assertNull("缺 header 的条目不进索引", reopened.find("headerless"));
    }

    /**
     * <b>meta 里 digest 不合法的条目不得进索引</b>（第 70 路 R70-I4）。
     *
     * <p>摘要是下载侧的校验根，旧实现只校验 header 的十六进制：{@code digest=zz} 的条目照样进索引——
     * 列表里看得见、片也下得动，但下载侧一取摘要就抛，该条目永远下载不下来（只能人工清目录）。
     * 「十六进制但长度不对」同样拼不回档案，一并按畸形条目跳过。</p>
     */
    @Test
    public void anEntryWhoseDigestIsNotASha256IsSkipped() throws Exception {
        Path root = Files.createTempDirectory("qz-library-digest");
        Path staging = Files.createTempDirectory("qz-library-digest-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "healthy", "owner-a", Visibility.PUBLIC);
        storeEntry(BlueprintLibrary.open(root), staging, "bad-digest", "owner-a", Visibility.PUBLIC);

        Path metaFile = root.resolve("bad-digest").resolve("meta");
        for (String badDigest : new String[] { "zz", "abc", "0011" }) {
            rewriteDigest(metaFile, badDigest);
            BlueprintLibrary reopened = BlueprintLibrary.open(root);
            assertEquals("digest 非法的条目不得进索引：" + badDigest, 1, reopened.size());
            assertNotNull("健康条目必须照常可读", reopened.find("healthy"));
            assertNull(reopened.find("bad-digest"));
        }
    }

    /**
     * <b>meta 里的大写摘要必须被归一化并可读</b>（第 73 路 R73-O1）。
     *
     * <p>{@code fromStored} 把磁盘文本规范成小写（{@code digest()} 的契约是小写）。大写文本若被当成
     * 「另一种摘要」拒掉，手改或跨工具写出的库会整目录从索引里消失——这是「非法摘要跳过」判据的另一侧，
     * 此前只有一侧有用例。</p>
     */
    @Test
    public void anUppercaseDigestInTheStoredMetaIsNormalisedAndReadable() throws Exception {
        Path root = Files.createTempDirectory("qz-library-digest-case");
        Path staging = Files.createTempDirectory("qz-library-digest-case-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "uppercase", "owner-a", Visibility.PUBLIC);
        BlueprintEntry stored = library.find("uppercase");

        rewriteDigest(
            root.resolve("uppercase").resolve("meta"), stored.digest().toUpperCase(java.util.Locale.ROOT));

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        assertEquals("大写摘要必须仍被接受", 1, reopened.size());
        BlueprintEntry found = reopened.find("uppercase");
        assertNotNull(found);
        assertEquals("摘要必须规范成小写（digest() 的契约）", stored.digest(), found.digest());
    }

    /**
     * <b>目录名不等于 meta 里的 id 的条目不得进索引</b>（第 69 路 R69-I1）。
     *
     * <p>入库是「先写 {@code .staging-*} 再整目录改名」：崩溃残留的 staging 目录里 meta 与片都齐全，
     * 只按内容读就会把它当成健康条目——索引说有、按 id 去找却找不到（{@code readShardFrame} 抛
     * {@code NoSuchFileException}）。这条判据同时把 id 钉成单个目录名，meta 里写相对路径也无法越出库根。</p>
     */
    @Test
    public void anEntryWhoseDirectoryNameDiffersFromItsIdIsSkipped() throws Exception {
        Path root = Files.createTempDirectory("qz-library-dirname");
        Path staging = Files.createTempDirectory("qz-library-dirname-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "real-id", "owner-a", Visibility.PRIVATE);

        Path leftover = Files.createDirectories(root.resolve(".staging-leftover"));
        Files.write(leftover.resolve("meta"), ("id=ghost\nname=半份\nownerId=owner-a\nownerName=a\n"
            + "createdAt=1\nvisibility=PRIVATE\ndimension=0\nminX=0\nminY=0\nminZ=0\nmaxX=1\nmaxY=1\n"
            + "maxZ=1\noriginX=0\noriginY=0\noriginZ=0\nshards=1\ndigest=00\nheader=51\nbytes=0\n")
            .getBytes(StandardCharsets.UTF_8));
        Files.write(leftover.resolve("shard-0.bin"), new byte[] { 1 });

        BlueprintLibrary library = BlueprintLibrary.open(root);
        assertEquals("目录名不等于 id 的条目不得进索引", 1, library.size());
        assertNotNull(library.find("real-id"));
        assertNull("崩溃残留的 staging 目录不得被当成条目", library.find("ghost"));
    }

    /**
     * <b>meta 内容非法（不是 UTF-8）只坏自己一条</b>（第 69 路 R69-I2）。
     *
     * <p>旧实现让整个 {@code open} 抛 {@code MalformedInputException}：一条坏 meta 就能让整库不可用。
     * 判据是「库仍然可用、健康条目照常可读」；坏条目被跳过的路径有两条（解码报错按畸形跳过；解码器
     * 把非法字节替换掉时，解析出的 id 与目录名不符同样被跳过），本条只钉住对外契约。</p>
     */
    @Test
    public void aMetaFileThatIsNotUtf8IsSkippedInsteadOfBreakingTheWholeLibrary() throws Exception {
        Path root = Files.createTempDirectory("qz-library-encoding");
        Path staging = Files.createTempDirectory("qz-library-encoding-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "healthy", "owner-a", Visibility.PUBLIC);

        Path broken = Files.createDirectories(root.resolve("bad-encoding"));
        Files.write(broken.resolve("meta"), new byte[] { (byte) 0xC3, (byte) 0x28, 'i', 'd', '=', 0 });

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        assertEquals("非法编码的 meta 只坏自己一条", 1, reopened.size());
        assertNotNull(reopened.find("healthy"));
    }

    /**
     * <b>入库失败不得在库根留下任何痕迹</b>（第 69 路 R69-O3：原子入库此前零守卫）。
     *
     * <p>用「已关闭的片存储」制造写片中途失败。就地写入的实现会留下半份 {@code <id>/} 目录——下次扫描
     * 就是一条坏条目；先写 staging 再整目录改名的实现两样都不该留。</p>
     */
    @Test
    public void aFailedStoreLeavesNoTraceInTheLibraryRoot() throws Exception {
        Path root = Files.createTempDirectory("qz-library-atomic");
        Path staging = Files.createTempDirectory("qz-library-atomic-staging");
        ShardStore shards = store(staging, 2L, 2);
        shards.close();
        BlueprintLibrary library = BlueprintLibrary.open(root);

        try {
            library.store(metadata("bp-atomic", "半份", "owner-a", Visibility.PRIVATE), shards);
            fail("已关闭的片存储必须让入库失败");
        } catch (IOException | RuntimeException expected) {
            // 期望：失败入库不留痕
        }

        assertEquals("失败入库不得留下条目", 0, BlueprintLibrary.open(root).size());
        java.util.List<Path> leftovers = new java.util.ArrayList<Path>();
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path child : stream) {
                leftovers.add(child);
            }
        }
        assertTrue("失败入库不得在库根留下 " + leftovers, leftovers.isEmpty());
    }

    /** 把 meta 的 digest 行替换成给定文本（模拟手改 / 写坏的元数据）。 */
    private static void rewriteDigest(Path metaFile, String digest) throws Exception {
        StringBuilder rebuilt = new StringBuilder();
        for (String line : Files.readAllLines(metaFile, StandardCharsets.UTF_8)) {
            rebuilt.append(line.startsWith("digest=") ? "digest=" + digest : line).append('\n');
        }
        Files.write(metaFile, rebuilt.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * <b>列表必须按创建时间升序、同刻按 id 稳定排序</b>（第 69 路 R69-O4：排序此前零守卫）。
     *
     * <p>列表顺序是界面稳定性的前提：没有这条判据，删掉排序也不会有人发现（全仓 0 红）。</p>
     */
    @Test
    public void listIsOrderedByCreationTimeThenId() throws Exception {
        Path root = Files.createTempDirectory("qz-library-order");
        Path staging = Files.createTempDirectory("qz-library-order-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "b-second", "owner-a", Visibility.PUBLIC);
        storeEntry(library, staging, "a-first", "owner-a", Visibility.PUBLIC);

        java.util.List<BlueprintEntry> ordered = library.list();
        assertEquals(2, ordered.size());
        assertEquals("创建时间相同时按 id 稳定排序", "a-first", ordered.get(0).id());
        assertEquals("b-second", ordered.get(1).id());
    }
}
