package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Collections;

import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader.Entry;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader.LoadedBlueprint;

public class ClientPlacementFilesAndSessionTest {
    private club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport rulesScope;

    @org.junit.Before public void publishContentRules() throws Exception {
        rulesScope = new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport();
        rulesScope.publish();
    }

    @org.junit.After public void restoreContentRules() {
        if (rulesScope != null) rulesScope.close();
    }

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void loaderListsRootPlusExactlyOneGroupLevelOfRegularQzbpFiles() throws Exception {
        Path game = temporaryFolder.newFolder("list-game").toPath();
        Blueprint blueprint = emptyBlueprint("list", 1, 1, 1);
        Path directory = blueprintDirectory(game);
        writeBlueprint(game, "zeta.qzbp", blueprint);
        writeBlueprint(game, "Alpha.qzbp", blueprint);
        Files.write(directory.resolve("ignored.txt"), new byte[] { 1 });
        Files.createDirectory(directory.resolve("directory.qzbp"));
        // 一层分组进列表；二级分组不进——分组刻意不做嵌套（BlueprintPaths）。
        Path group = Files.createDirectory(directory.resolve("castle"));
        writeBlueprintAt(group.resolve("tower.qzbp"), blueprint);
        Path secondLevel = Files.createDirectories(group.resolve("inner"));
        writeBlueprintAt(secondLevel.resolve("deep.qzbp"), blueprint);

        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        List<Entry> entries = loader.list().getEntries();

        assertEquals(directory.toAbsolutePath().normalize(), loader.getDirectory());
        assertEquals(3, entries.size());
        assertEquals("Alpha.qzbp", entries.get(0).getFileName());
        assertNull(entries.get(0).getGroup());
        assertEquals("tower.qzbp", entries.get(1).getFileName());
        assertEquals("castle", entries.get(1).getGroup());
        assertEquals("zeta.qzbp", entries.get(2).getFileName());
        assertEquals(Files.size(entries.get(1).getPath()), entries.get(1).getByteLength());
        assertTrue(entries.get(1).getLastModifiedMillis() > 0L);
        assertNotNull(entries.get(1).getHeader());
        assertEquals("castle/tower.qzbp", entries.get(1).getLocationLabel());
        assertEquals("Alpha.qzbp", entries.get(0).getLocationLabel());
        // 二级分组里的文件必须不在列表里（断言「没被列出来」，而不是断言刚写进去的文件存在）。
        Path deepFile = secondLevel.resolve("deep.qzbp").toAbsolutePath().normalize();
        for (Entry listed : entries) {
            assertFalse("二级分组的文件不该被列出：" + listed.getPath(), deepFile.equals(listed.getPath()));
        }
        assertThrows(UnsupportedOperationException.class, () -> entries.clear());
    }

    @Test
    public void groupEntriesSkipDirectoriesNamedLikeBlueprintsAndReportCompleteness() throws Exception {
        Path game = temporaryFolder.newFolder("group-shape-game").toPath();
        Path group = Files.createDirectories(blueprintDirectory(game).resolve("castle"));
        writeBlueprintAt(group.resolve("tower.qzbp"), emptyBlueprint("tower", 1, 1, 1));
        // 分组里一个名字像蓝图的**目录**：不是普通文件，不该进列表（根目录那份同名用例见既有测试）。
        Files.createDirectory(group.resolve("directory.qzbp"));

        BlueprintFileLoader.Listing listing = new BlueprintFileLoader(game).list();

        assertEquals(1, listing.getEntries().size());
        assertEquals("tower.qzbp", listing.getEntries().get(0).getFileName());
        assertTrue(listing.isComplete());
        assertTrue(listing.getUnreadableGroups().isEmpty());
    }

    @Test
    public void groupNamesComeFromDirectoriesSoEmptyGroupsAreListed() throws Exception {
        Path game = temporaryFolder.newFolder("group-names-game").toPath();
        Path root = blueprintDirectory(game);
        Files.createDirectories(root.resolve("空分组"));
        Path castle = Files.createDirectories(root.resolve("castle"));
        writeBlueprintAt(castle.resolve("tower.qzbp"), emptyBlueprint("tower", 1, 1, 1));
        // 二级目录不是分组；普通文件也不是。
        Files.createDirectories(castle.resolve("inner"));
        Files.write(root.resolve("notes.txt"), new byte[] { 1 });
        // 名字超出可用口径的分组（22 个汉字 = 66 字节）不进提示：界面既写不回这个名字、也移不进去，
        // 列出来只会让人白试一次（其中的蓝图照旧由 list() 列出）。
        StringBuilder oversized = new StringBuilder();
        for (int index = 0; index < 22; index++) {
            oversized.append('城');
        }
        Files.createDirectories(root.resolve(oversized.toString()));

        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        List<String> groups = loader.listGroupNames();

        // 空分组也要在列：刚新建完还没放东西的分组正是这种状态，只从条目聚合会让界面说「还没有分组」。
        assertEquals(java.util.Arrays.asList("castle", "空分组"), groups);
        assertThrows(UnsupportedOperationException.class, () -> groups.add("x"));

        // 蓝图目录还不存在时是空列表，而不是抛异常。
        Path fresh = temporaryFolder.newFolder("group-names-fresh").toPath();
        assertTrue(new BlueprintFileLoader(fresh).listGroupNames().isEmpty());
    }

    @Test
    public void groupedFilesLoadAndReadHeadersThroughTheSameGuards() throws Exception {
        Path game = temporaryFolder.newFolder("group-load-game").toPath();
        Path group = Files.createDirectories(blueprintDirectory(game).resolve("城堡"));
        Path grouped = group.resolve("tower.qzbp");
        writeBlueprintAt(grouped, namedBlueprint("tower", "塔", 2, 2, 2));

        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        Entry entry = loader.list().getEntries().get(0);

        assertEquals("城堡", entry.getGroup());
        assertEquals("塔", entry.getDisplayName());
        assertEquals("塔", loader.readHeader(grouped).getName());
        assertEquals("塔", loader.load(entry).getBlueprint().getHeader().getName());

        // 二级分组下的文件即使内容合法也读不进来：读取侧的守卫与列举侧同源。
        Path deep = Files.createDirectories(group.resolve("inner")).resolve("deep.qzbp");
        writeBlueprintAt(deep, namedBlueprint("deep", "Deep", 1, 1, 1));
        assertThrows(java.io.IOException.class, () -> loader.readHeader(deep));
    }

    @Test
    public void loaderStrictlyDecodesAndDefendsReturnedBytes() throws Exception {
        Path game = temporaryFolder.newFolder("load-game").toPath();
        Blueprint blueprint = emptyBlueprint("valid", 2, 2, 2);
        Path path = writeBlueprint(game, "valid.qzbp", blueprint);
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));

        assertEquals(path.toAbsolutePath().normalize(), loaded.getPath());
        assertEquals("valid.qzbp", loaded.getFileName());
        assertEquals(blueprint, loaded.getBlueprint());
        byte[] first = loaded.getQzbp();
        byte[] expected = first.clone();
        first[0] ^= 1;
        assertArrayEquals(expected, loaded.getQzbp());

        Files.write(path, new byte[] { 0 }, StandardOpenOption.APPEND);
        assertThrows(java.io.IOException.class, () -> loader.load(loader.list().getEntries().get(0)));
    }

    @Test
    public void loaderRejectsEmptyAndOversizedFilesBeforeDecode() throws Exception {
        Path emptyGame = temporaryFolder.newFolder("empty-game").toPath();
        Path emptyDirectory = blueprintDirectory(emptyGame);
        Files.createDirectories(emptyDirectory);
        Files.write(emptyDirectory.resolve("empty.qzbp"), new byte[0]);
        BlueprintFileLoader emptyLoader = new BlueprintFileLoader(emptyGame);
        assertThrows(java.io.IOException.class, () -> emptyLoader.load(emptyLoader.list().getEntries().get(0)));

        Path largeGame = temporaryFolder.newFolder("large-game").toPath();
        Path largeDirectory = blueprintDirectory(largeGame);
        Files.createDirectories(largeDirectory);
        Path large = largeDirectory.resolve("large.qzbp");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength((long) Integer.MAX_VALUE + 1L);
        }
        BlueprintFileLoader largeLoader = new BlueprintFileLoader(largeGame);
        assertThrows(java.io.IOException.class, () -> largeLoader.load(largeLoader.list().getEntries().get(0)));
    }

    /**
     * 列举与打开的分工：列举只校验框架，所以头部读得出、列表有尺寸可显示；整份解码按放置预算走。
     *
     * <p><b>覆盖已如实降级</b>：2026-09-19 用户裁定「可创建 == 可放置，且几乎无上限」后，本用例原先
     * 「600 &gt; {@code DEFAULT_MAX_DIMENSION}(512) 所以 {@code load()} 抛 TooLarge」的构造不再成立
     * （600 现在放得下）。想在这里造出超限就得收紧运行态，而运行态 bootstrap 是<b>进程级一次性初始化</b>
     * （客户端测试自己 bootstrap 会撞掉服务端测试的初始化，实测如此），所以超限那一跳移交
     * {@code QzbpDecodeHardeningTest}——那里用<b>显式传入的策略</b>验「超限被拒」，不依赖配置层。
     * 本用例只保留它独有的那一半：<b>列举必须读得出头部</b>，否则界面只会回退成「尺寸未知」。</p>
     */
    @Test
    public void loaderListsOversizedBlueprintsAndOpensThemUnderTheUnlimitedDefault() throws Exception {
        Path game = temporaryFolder.newFolder("over-budget-game").toPath();
        // 尺寸 600 在默认下已<b>不</b>超限（用户 2026-09-19 裁定「默认可创建 == 可放置，且几乎无上限」），
        // 所以这里显式把运行态收到 512 来造出「放不下」的场景：列举只校验框架，头部读得出、列表有尺寸可
        // 显示；整份解码仍按放置预算拒绝。「已下载、但当前放不下」的两个半边各有归属——列举不许把文件
        // 变成不可见的，打开则必须如实说清是哪一类失败。
        // 尺寸跨 16 边界，派生 cell 有多个，必须用填满全部 cell 的 fullBlueprint 才能 build。
        Blueprint blueprint = fullBlueprint("huge", 600, 1, 1);
        writeBlueprint(game, "huge.qzbp", blueprint);
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        Entry entry = loader.list().getEntries().get(0);

        BlueprintHeader header = entry.getHeader();
        assertNotNull("列举必须读出头部，否则界面只会回退成「尺寸未知」", header);
        assertEquals(600L, header.getSizeX());
        assertEquals("Test", header.getName());

        // 默认不设卡：600 的蓝图现在读得出来也打得开（这正是用户裁定要的行为）
        assertNotNull("默认不设卡时必须能打开", loader.load(entry));
    }

    /**
     * 列举策略的契约：放置预算放开，但字符串声明以<b>文件自身长度</b>为界。
     *
     * <p>这条断言替代的是「一次 OOM 复现」：第 76 路审查实测，若列举退回
     * {@code BlueprintDecodePolicy.permissive()}，一份 19 字节、声明 1.5 GiB 的伪造件会让 {@code list()}
     * 按声明分配并抛 {@code OutOfMemoryError}（96m 与 512m 两种堆下都复现）。纯靠端到端用例守不住它
     * ——堆足够大时那次分配会「成功」，随后因字节不足抛 IOException，条目照样回退成 header=null，
     * 看起来一切正常。</p>
     */
    @Test
    public void listingPolicyBoundsStringDeclarationsByTheFileItself() {
        BlueprintDecodePolicy policy = ClientDecodePolicies.listingRead(19L);
        assertEquals(19L, policy.getMaxStringBytes());
        assertEquals(19L, policy.getMaxTotalStringBytes());
        // 巨构头部仍须读得出：除字符串字节外的九项一律放开。
        assertEquals(Long.MAX_VALUE, policy.getMaxDimension());
        assertEquals(Long.MAX_VALUE, policy.getMaxCellCount());
        assertEquals(Long.MAX_VALUE, policy.getMaxTotalStates());

        assertThrows(IllegalArgumentException.class, () -> ClientDecodePolicies.listingRead(-1L));
    }

    @Test
    public void forgedStringDeclarationsAreRejectedBeforeAnyAllocation() throws Exception {
        Path game = temporaryFolder.newFolder("forged-game").toPath();
        Path directory = blueprintDirectory(game);
        Files.createDirectories(directory);
        byte[] forged = forgedHeaderBytes();
        Path path = directory.resolve("forged.qzbp");
        Files.write(path, forged);
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        Entry entry = loader.list().getEntries().get(0);

        assertEquals((long) forged.length, entry.getByteLength());
        assertNull("声明长度远超载体时必须被拒（header 归 null），不得按声明分配", entry.getHeader());
    }

    /**
     * 载体只有十余字节、却声明一个 1.5 GiB 的 id 字符串的伪造 QZBP 头部。
     *
     * <p>声明值刻意落在 {@code [fileBytes, Integer.MAX_VALUE]} 区间：超过 int 域的声明会被
     * {@code readString} 的容量判据先挡下，那样就测不到「上界是否真的生效」。</p>
     */
    private static byte[] forgedHeaderBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('Q');
        out.write('Z');
        out.write('B');
        out.write('P');
        out.write(3); // FORMAT_VERSION
        long declared = 1610612736L; // 1.5 GiB
        while (declared >= 0x80L) {
            out.write((int) (declared & 0x7FL) | 0x80);
            declared >>>= 7;
        }
        out.write((int) declared);
        return out.toByteArray();
    }

    @Test
    public void projectionModelBindingRequiresContentTransformAndExactBounds() throws Exception {
        Path game = temporaryFolder.newFolder("projection-model-identity").toPath();
        writeBlueprint(game, "model.qzbp", emptyBlueprint("model", 2, 2, 2));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(loaded, 0, RegionBounds.at(0, 64, 0, 2, 2, 2));
        ProjectionBox exactBox = new ProjectionBox(0, 64, 0, 1, 65, 1);
        String digest = BudgetIdentity.digest(loaded.getQzbp());

        assertFalse("几何相同但没有内容身份证据，只能用 marker", session.acceptsProjectionTarget(
            modelTarget("", OrthogonalTransform.identity(), exactBox)));
        assertFalse("不同蓝图即使尺寸相同也不能共用模型", session.acceptsProjectionTarget(
            modelTarget(BudgetIdentity.digest(new byte[] { 1, 2, 3 }), OrthogonalTransform.identity(), exactBox)));
        assertTrue(session.acceptsProjectionTarget(modelTarget(digest, OrthogonalTransform.identity(), exactBox)));
        assertFalse("范围覆盖不能代替完整位置一致", session.acceptsProjectionTarget(
            modelTarget(digest, OrthogonalTransform.identity(), new ProjectionBox(0, 64, 0, 2, 65, 1))));
        assertFalse("立方蓝图旋转不改变尺寸，但姿态不同仍不能共用模型", session.acceptsProjectionTarget(
            modelTarget(digest, OrthogonalTransform.quarterTurnY(), exactBox)));
    }

    private static ProjectionTargetView modelTarget(String digest, OrthogonalTransform transform, ProjectionBox box) {
        ProjectionReadout readout = new ProjectionReadout(17L, "Tester", ProjectionState.MARKED,
            0, 0, 64, 0, box, transform, 0L, 0L, false, Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withBlueprintDigest(digest)
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 8L, 0L, 0L, false, ""));
        return new ProjectionTargetView(readout).observeReadout(readout);
    }

    @Test
    public void sessionKeepsTransientPlacementStateAndLocksDuringSubmit() throws Exception {
        Path game = temporaryFolder.newFolder("session-game").toPath();
        writeBlueprint(game, "session.qzbp", emptyBlueprint("session", 2, 2, 2));
        LoadedBlueprint loaded = new BlueprintFileLoader(game).load(new BlueprintFileLoader(game).list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            7,
            RegionBounds.at(10, 20, 30, 2, 2, 2));

        assertEquals(7, session.getDimension());
        assertEquals("session.qzbp", session.getFileName());
        assertFalse(session.isForce());
        ClientPlacementSession.CameraAngles initial = session.lookAt(11.0D, 21.0D, 29.0D);
        assertEquals(0.0F, initial.getYaw(), 0.0F);
        assertEquals(0.0F, initial.getPitch(), 0.0F);

        session.movePlayerSpace(1, 0, 0, 0.0F);
        session.movePlayerSpace(0, -1, 0, 0.0F);
        session.movePlayerSpace(0, 0, 1, 0.0F);
        assertEquals(9, session.getBounds().minX());
        assertEquals(19, session.getBounds().minY());
        assertEquals(31, session.getBounds().minZ());
        session.adjustYaw(365.0F);
        session.adjustPitch(100.0F);
        assertEquals(5.0F, session.getYawOffset(), 0.0F);
        assertEquals(85.0F, session.getPitchOffset(), 0.0F);
        session.setForce(true);
        assertTrue(session.isForce());

        club.heiqi.qz_architect.blueprint.placement.LayerOrder order =
            new club.heiqi.qz_architect.blueprint.placement.LayerOrder(PlacementScope.AXIS_Z,
                club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.DESCENDING);
        session.setLayerOrder(order);
        assertEquals(order, session.getLayerOrder());
        assertEquals(8L, session.getBounds().sizeX() * session.getBounds().sizeY() * session.getBounds().sizeZ());
        session.beginSubmit(42L);
        assertTrue(session.isSubmitting());
        assertEquals(42L, session.getRequestId());
        assertThrows(IllegalStateException.class, () -> session.movePlayerSpace(1, 0, 0, 0.0F));
        assertThrows(IllegalStateException.class, () -> session.adjustYaw(5.0F));
        assertThrows(IllegalStateException.class, () -> session.setForce(false));
        assertThrows(IllegalStateException.class, () -> session.setLayerOrder(
            club.heiqi.qz_architect.blueprint.placement.LayerOrder.DEFAULT));
        assertEquals(order, session.getLayerOrder());
        assertThrows(IllegalStateException.class, () -> session.beginSubmit(43L));
        session.endSubmit();
        assertFalse(session.isSubmitting());
        session.setForce(false);
        assertFalse(session.isForce());
    }

    @Test
    public void playerSpaceMovementUsesNearestHorizontalFacing() throws Exception {
        Path game = temporaryFolder.newFolder("player-space-game").toPath();
        writeBlueprint(game, "player-space.qzbp", emptyBlueprint("player-space", 2, 2, 2));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));

        assertPlayerMove(loaded, 0.0F, 0, 0, 1, 10, 20, 31);
        assertPlayerMove(loaded, 90.0F, 0, 0, 1, 9, 20, 30);
        assertPlayerMove(loaded, 180.0F, 0, 0, 1, 10, 20, 29);
        assertPlayerMove(loaded, -90.0F, 0, 0, 1, 11, 20, 30);
        assertPlayerMove(loaded, 0.0F, 1, 0, 0, 9, 20, 30);
        assertPlayerMove(loaded, 90.0F, 1, 0, 0, 10, 20, 29);
        assertPlayerMove(loaded, 180.0F, 1, 0, 0, 11, 20, 30);
        assertPlayerMove(loaded, -90.0F, 1, 0, 0, 10, 20, 31);
        assertPlayerMove(loaded, 1350.0F, 0, 1, 0, 10, 21, 30);

        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> session.movePlayerSpace(1, 0, 1, 0.0F));
        assertThrows(IllegalArgumentException.class, () -> session.movePlayerSpace(1, 0, 0, Float.NaN));
    }

    @Test
    public void sessionRequiresBoundsMatchingDecodedBlueprintDimensions() throws Exception {
        Path game = temporaryFolder.newFolder("bounds-game").toPath();
        writeBlueprint(game, "bounds.qzbp", emptyBlueprint("bounds", 2, 2, 2));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));

        assertThrows(IllegalArgumentException.class, () -> new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(0, 0, 0, 1, 2, 2)));
    }

    @Test
    public void sessionScopeAndBoundsAlwaysCoverTheWholeBlueprint() throws Exception {
        Path game = temporaryFolder.newFolder("scope-game").toPath();
        writeBlueprint(game, "scope.qzbp", fullBlueprint("scope", 17, 17, 17));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 17, 17, 17));

        // 创建只能全域：扫描作用域和外框都保持完整蓝图。
        assertEquals(PlacementScope.full(17, 17, 17), session.scope());
        assertSame(session.getBounds(), session.scopedBounds());

    }

    @Test
    public void fullScopeFollowsTransformedDimensions() throws Exception {
        Path game = temporaryFolder.newFolder("full-transform-game").toPath();
        writeBlueprint(game, "full-transform.qzbp", emptyBlueprint("full-transform", 2, 3, 4));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 3, 4));


        // 变换后仍扫描完整体积，不能留下变换前的裁域。
        session.applyTransform(OrthogonalTransform.quarterTurnY());
        assertEquals(PlacementScope.full(4, 3, 2), session.scope());
        assertEquals(3L, session.getBounds().sizeY());

        session.resetTransform();
        session.applyTransform(OrthogonalTransform.quarterTurnZ());
        assertEquals(PlacementScope.full(3, 2, 4), session.scope());
        assertSame(session.getBounds(), session.scopedBounds());
    }

    @Test
    public void sessionComposesTransformsResizesBoundsAndKeepsModeTransient() throws Exception {
        Path game = temporaryFolder.newFolder("transform-game").toPath();
        writeBlueprint(game, "transform.qzbp", emptyBlueprint("transform", 2, 3, 4));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 3, 4));

        session.applyTransform(OrthogonalTransform.quarterTurnY());
        assertEquals(OrthogonalTransform.quarterTurnY(), session.getTransform());
        assertEquals(4L, session.getBounds().sizeX());
        assertEquals(3L, session.getBounds().sizeY());
        assertEquals(2L, session.getBounds().sizeZ());
        assertEquals(10, session.getBounds().minX());
        assertEquals(20, session.getBounds().minY());
        assertEquals(30, session.getBounds().minZ());

        session.setSkipUnplaceable(true);
        assertEquals(PlacementMode.SKIP_UNPLACEABLE, session.getPlacementMode());
        session.resetTransform();
        assertTrue(session.getTransform().isIdentity());
        assertEquals(2L, session.getBounds().sizeX());
        assertEquals(3L, session.getBounds().sizeY());
        assertEquals(4L, session.getBounds().sizeZ());
        assertArrayEquals(loaded.getQzbp(), session.getQzbp());
    }

    @Test
    public void transformUndoStepsBackThroughTheAppliedSequence() throws Exception {
        Path game = temporaryFolder.newFolder("undo-game").toPath();
        writeBlueprint(game, "undo.qzbp", emptyBlueprint("undo", 2, 3, 4));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 3, 4));

        assertFalse(session.canUndoTransform());
        assertFalse(session.undoTransform());

        session.applyTransform(OrthogonalTransform.quarterTurnY());
        OrthogonalTransform afterOne = session.getTransform();
        session.applyTransform(OrthogonalTransform.quarterTurnY());
        assertTrue(session.canUndoTransform());
        assertFalse(afterOne.equals(session.getTransform()));

        assertTrue(session.undoTransform());
        assertEquals(afterOne, session.getTransform());
        assertEquals(4L, session.getBounds().sizeX());
        assertEquals(3L, session.getBounds().sizeY());
        assertEquals(2L, session.getBounds().sizeZ());

        assertTrue(session.undoTransform());
        assertTrue(session.getTransform().isIdentity());
        assertEquals(2L, session.getBounds().sizeX());
        assertFalse(session.canUndoTransform());
    }

    @Test
    public void stepMoveAdvancesExactlyTheRequestedUnitsOnOneAxis() throws Exception {
        Path game = temporaryFolder.newFolder("step-game").toPath();
        writeBlueprint(game, "step.qzbp", emptyBlueprint("step", 2, 2, 2));
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 2, 2));

        // yaw 0 -> facing 0：right 轴映射到 -X，因此 right = -1 时 X 增大。
        session.movePlayerSpace(-1, 0, 0, 16, 0.0F);
        assertEquals(10 + 16, session.getBounds().minX());
        session.movePlayerSpace(0, 1, 0, 8, 0.0F);
        assertEquals(20 + 8, session.getBounds().minY());
        assertEquals(30, session.getBounds().minZ());

        assertThrows(
            IllegalArgumentException.class, () -> session.movePlayerSpace(1, 0, 0, 0, 0.0F));
        assertThrows(
            IllegalArgumentException.class,
            () -> session.movePlayerSpace(1, 0, 0, ClientPlacementSession.MAX_MOVE_STEP + 1, 0.0F));
        // 方向仍然不许斜向：步长只放大幅度，不放宽单轴契约。
        assertThrows(
            IllegalArgumentException.class, () -> session.movePlayerSpace(1, 1, 0, 4, 0.0F));
    }

    @Test
    public void loaderExposesHeaderDisplayNameAndFallsBackToFileName() throws Exception {
        Path game = temporaryFolder.newFolder("display-game").toPath();
        writeBlueprint(game, "named.qzbp", namedBlueprint("named", "我的房子", 1, 1, 1));
        Files.write(blueprintDirectory(game).resolve("garbage.qzbp"), new byte[] { 1, 2, 3, 4 });

        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        List<Entry> entries = loader.list().getEntries();

        assertEquals(2, entries.size());
        assertEquals("garbage.qzbp", entries.get(0).getFileName());
        assertEquals(null, entries.get(0).getDisplayName());
        assertEquals("named.qzbp", entries.get(1).getFileName());
        assertEquals("我的房子", entries.get(1).getDisplayName());
    }

    @Test
    public void loaderDisplaysOversizedLegacyNamesWithoutRewritingThem() throws Exception {
        Path game = temporaryFolder.newFolder("legacy-name-game").toPath();
        String longName = repeat("名", 64);
        writeBlueprint(game, "legacy.qzbp", namedBlueprint("legacy", longName, 1, 1, 1));

        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        Entry entry = loader.list().getEntries().get(0);

        assertEquals(longName, entry.getDisplayName());
        assertEquals(longName, loader.readHeader(entry.getPath()).getName());
    }

    private static Path writeBlueprint(Path game, String fileName, Blueprint blueprint) throws Exception {
        Path directory = blueprintDirectory(game);
        Files.createDirectories(directory);
        Path path = directory.resolve(fileName);
        writeBlueprintAt(path, blueprint);
        return path;
    }

    private static void writeBlueprintAt(Path path, Blueprint blueprint) throws Exception {
        try (OutputStream output = Files.newOutputStream(path)) {
            QzbpCodec.write(blueprint, output);
        }
    }

    private static void assertPlayerMove(
        LoadedBlueprint loaded,
        float yaw,
        int right,
        int up,
        int forward,
        int expectedX,
        int expectedY,
        int expectedZ) {
        ClientPlacementSession session = new ClientPlacementSession(
            loaded,
            0,
            RegionBounds.at(10, 20, 30, 2, 2, 2));
        session.movePlayerSpace(right, up, forward, yaw);
        assertEquals(expectedX, session.getBounds().minX());
        assertEquals(expectedY, session.getBounds().minY());
        assertEquals(expectedZ, session.getBounds().minZ());
    }

    private static Path blueprintDirectory(Path game) {
        return game.resolve("qz_architect").resolve("blueprints");
    }

    private static Blueprint emptyBlueprint(String path, long sizeX, long sizeY, long sizeZ) {
        return namedBlueprint(path, "Test", sizeX, sizeY, sizeZ);
    }

    /** 覆盖全部派生 cell 的空蓝图（跨 16 边界的尺寸需要多个 cell）。 */
    private static Blueprint fullBlueprint(String path, long sizeX, long sizeY, long sizeZ) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:" + path), "Test", sizeX, sizeY, sizeZ);
        Blueprint.Builder builder = Blueprint.builder(header);
        for (long cell = 0L; cell < header.getCellCount(); cell++) {
            builder.append(emptyCell());
        }
        return builder.build();
    }

    private static Blueprint namedBlueprint(String path, String name, long sizeX, long sizeY, long sizeZ) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:" + path), name, sizeX, sizeY, sizeZ);
        return Blueprint.builder(header).append(emptyCell()).build();
    }

    private static String repeat(String value, int count) {
        StringBuilder builder = new StringBuilder(value.length() * count);
        for (int index = 0; index < count; index++) {
            builder.append(value);
        }
        return builder.toString();
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }

}
