package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Placement;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 宿主端口执行已声明动作；完整安装组在一次有界宿主机会执行，结果未知时保留现场与已扣材料。 */
public final class ForgeConstructionWorld implements ConstructionCapability.Source {

    /** 仅由平台Service提供已授权施工人的身份与即时活性；核心不持有玩家或权限类型。 */
    public static final class PlayerContext {
        private final com.mojang.authlib.GameProfile profile;
        private final java.util.function.BooleanSupplier valid;

        public PlayerContext(com.mojang.authlib.GameProfile profile, java.util.function.BooleanSupplier valid) {
            this.profile = java.util.Objects.requireNonNull(profile);
            this.valid = java.util.Objects.requireNonNull(valid);
        }
    }

    private final Thread host = Thread.currentThread();
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private final club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content;
    private final InstanceFacts fixed;
    private final Mode mode;
    private final WorldServer world;
    // 已由Service授权的当前施工玩家；仅新车受理写owner，动态观察构造不提供此上下文。
    private final PlayerContext player;
    private final ForgeConstructionChunks chunks;
    private final ForgeBlockPlacement placement;
    private final long cellBytes;
    private boolean closed;

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode) {
        this(fixed, world, mode, club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot());
    }

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content) {
        this(fixed, world, mode, content, null);
    }

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content, PlayerContext player) {
        this.content = content;
        this.player = player;
        if (world == null || world.isRemote || world.provider.dimensionId != fixed.dimension)
            throw new IllegalArgumentException("建造实例世界不符");
        this.fixed = fixed;
        this.mode = java.util.Objects.requireNonNull(mode);
        this.world = world;
        this.chunks = new ForgeConstructionChunks(world);
        this.placement = new ForgeBlockPlacement(world, chunks, error -> {
            updateProblem.accept(error);
            club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG.error("[construction-update] 已执行动作的宿主更新失败", error);
        });
        long longest = 0;
        for (Object block : Block.blockRegistry) {
            String name = (String) Block.blockRegistry.getNameForObject(block);
            if (name != null) longest = Math.max(longest, name.length());
        }
        this.cellBytes = Math
            .addExact(Math.addExact(224L, Math.multiplyExact(longest, 2L)), content.maximumStateBytes());
    }

    @Override
    public long maximumCellBytes() {
        return cellBytes;
    }

    private void requireHost() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("建造世界访问必须在服务器宿主线程");
        if (closed) throw new IOException("建造世界用途已关闭");
    }

    private int[] position(Target target) throws IOException {
        long[] p = fixed.transform.cell(target.x, target.y, target.z);
        if (p[0] < -30000000 || p[0] >= 30000000
            || p[2] < -30000000
            || p[2] >= 30000000
            || p[1] < 0
            || p[1] >= world.getHeight()) throw new IOException("建造世界坐标越界");
        return new int[] { Math.toIntExact(p[0]), Math.toIntExact(p[1]), Math.toIntExact(p[2]) };
    }

    private final ForgeVehicleConstruction.Binding vehicle = new ForgeVehicleConstruction.Binding();
    private Target preparing;
    private boolean preparingWindow;
    private String preparationProblem = "";
    private List<int[]> regions = Collections.emptyList();

    @Override
    public boolean prepare(Target target) throws IOException {
        return prepare(target, System.nanoTime() + club.heiqi.qz_architect.platform.forge.ForgeJobDriver.budgetNanos());
    }

    @Override
    public boolean prepare(Target target, long deadline) throws IOException {
        requireHost();
        vehicle.retain(target);
        if (world.captureBlockSnapshots) throw new IOException("世界正在捕获其他动作快照，不能发起建造");
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            if (!placement.flush(deadline)) return false;
            preparationProblem = "";
            try {
                boolean ready = ForgeEntityConstruction.prepare(world, target, chunks, deadline);
                preparingWindow = !ready;
                return ready;
            } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap | ForgeConstructionChunks.CapacityGap gap) {
                preparationProblem = gap.getMessage();
                chunks.close();
                return true;
            }
        }
        int[] anchor = position(target);
        boolean append = placement.accepts(anchor[0], anchor[2]);
        for (Target member : target.members) {
            int[] point = position(member);
            append &= placement.accepts(point[0], point[2]);
        }
        if (!append && !placement.flush(deadline)) return false;
        if (preparing != target) {
            List<int[]> next = new ArrayList<>();
            region(next, target);
            for (Target member : target.members) region(next, member);
            regions = Collections.unmodifiableList(next);
            preparing = target;
            preparationProblem = "";
        }
        // 自由组合可以相距很远；只准备各成员邻域，逐区块取得而不填满整组包围矩形。
        preparingWindow = false;
        try {
            boolean ready = chunks.retainRegions(regions, deadline);
            preparingWindow = !ready;
            return ready;
        } catch (ForgeConstructionChunks.CapacityGap gap) {
            preparationProblem = gap.getMessage();
            chunks.close();
            return true;
        }
    }

    private void region(List<int[]> result, Target target) throws IOException {
        int[] p = position(target);
        int x = p[0] & ~15, z = p[2] & ~15;
        // 同一块内续写时占用集合保持完整，先前dirty列的传播邻域不会被下一格释放。
        result.add(new int[] { (x - 18) >> 4, (z - 18) >> 4, (x + 33) >> 4, (z + 33) >> 4 });
    }

    private Actual at(Target target, int[] p) throws IOException {
        if (target.content != null && club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT.equals(target.content.contract))
            return ForgeInventoryConstruction.read(world, p, target, content, player == null ? fixed.owner : player.profile.getId());
        Block block = world.getBlock(p[0], p[1], p[2]);
        String name = (String) Block.blockRegistry.getNameForObject(block);
        if (name == null) throw new IOException("现场方块缺少注册身份");
        boolean support = ForgeBlockInstallation.supported(world, p, target);
        int sourceToken = world.getBlockMetadata(p[0], p[1], p[2]);
        boolean tileEntity = world.getTileEntity(p[0], p[1], p[2]) != null;
        Interpretation observed = content
            .observeContent(name, sourceToken, world.getTileEntity(p[0], p[1], p[2]), target.interpretation);
        String problem = observed != null && name.equals(observed.identity)
            && (content.internalTileEntity(target.interpretation)
                || club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(name)) ? observed.problem : "";
        if (observed != null && club.heiqi.qz_architect.content.gregtech.GregTechContracts.BASIC_MACHINE.equals(observed.identity))
            problem = observed.problem;
        if (target.interpretation != null) {
            String installation = content.installationIdentity(target.interpretation);
            Object available = installation == null ? null : Block.blockRegistry.getObject(installation);
            int encoded = content.encode(target.interpretation);
            if (!(available instanceof Block) || !installation.equals(Block.blockRegistry.getNameForObject(available)))
                problem = "当前宿主缺少目标方块安装能力";
            else if (encoded < 0) {
                problem = content.configurationProblem(target.interpretation.identity, target.interpretation.state);
                if (problem.isEmpty()) problem = "当前宿主不能编码目标语义姿态";
            }
            else {
                String installationProblem = content
                    .installationProblem(target.interpretation, encoded, ((Block) available).hasTileEntity(encoded));
                if (!installationProblem.isEmpty()) problem = installationProblem;
                for (club.heiqi.qz_architect.core.construction.ConstructionData.Material material : content.materials(target.interpretation)) {
                    Object item = net.minecraft.item.Item.itemRegistry.getObject(material.identity);
                    if (!(item instanceof net.minecraft.item.Item)
                        || !material.identity.equals(net.minecraft.item.Item.itemRegistry.getNameForObject(item))) {
                        problem = "当前宿主缺少目标材料物品能力：" + material.identity;
                        break;
                    }
                }
            }
        }
        return new Actual(
            target,
            observed == null ? content.semanticIdentity(name) : observed.identity,
            observed == null ? null : observed.comparisonState(),
            sourceToken,
            observed == null ? tileEntity : observed.tileEntity,
            support,
            Collections.emptyList(),
            !tileEntity && (block.isAir(world, p[0], p[1], p[2]) || block.isReplaceable(world, p[0], p[1], p[2])),
            problem);
    }

    @Override
    public Actual read(Target target) throws IOException {
        requireHost();
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            if (!preparationProblem.isEmpty()) return new Actual(target, "qz:unknown_entity",
                club.heiqi.qz_architect.core.content.SemanticValue.properties(), 0, false, false, Collections.emptyList(), false, preparationProblem);
            return ForgeVehicleConstruction.accepts(target) ? ForgeVehicleConstruction.observe(world, target, chunks, false, vehicle)
                : ForgeEntityConstruction.observe(world, target, chunks, false);
        }
        if (preparing == target && !preparationProblem.isEmpty())
            return new Actual(target, "", null, 0, false, false, Collections.emptyList(), false, preparationProblem);
        int[] p = position(target);
        if (!chunks.holds(p[0], p[2])) throw new IllegalStateException("建造现场在所需区块准备完成前读取");
        Actual current = at(target, p);
        if (target.members.isEmpty()) return current;
        List<Actual> members = new ArrayList<>();
        for (Target member : target.members) members.add(at(member, position(member)));
        return new Actual(
            target,
            current.identity,
            current.state,
            current.sourceToken,
            current.tileEntity,
            current.solidSupport,
            members,
            current.replaceable,
            current.problem);
    }

    /** 观察不申请票据、不触发加载；支撑及成员邻域未加载时返回未知。 */
    public Actual observeLoaded(Target target) throws IOException {
        requireHost();
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition))
            return ForgeVehicleConstruction.accepts(target) ? ForgeVehicleConstruction.observe(world, target, chunks, true, vehicle)
                : ForgeEntityConstruction.observe(world, target, chunks, true);
        List<Target> members = new ArrayList<>();
        members.add(target);
        members.addAll(target.members);
        for (Target member : members) {
            int[] p = position(member);
            for (int x = (p[0] - 1) >> 4; x <= (p[0] + 1) >> 4; x++)
                for (int z = (p[2] - 1) >> 4; z <= (p[2] + 1) >> 4; z++)
                    if (!world.getChunkProvider().chunkExists(x, z)) return null;
        }
        Actual current = at(target, position(target));
        if (target.members.isEmpty()) return current;
        List<Actual> observed = new ArrayList<>();
        for (Target member : target.members) observed.add(at(member, position(member)));
        return new Actual(target, current.identity, current.state, current.sourceToken, current.tileEntity,
            current.solidSupport, observed, current.replaceable, current.problem);
    }

    private static boolean same(Actual a, Actual b) {
        return a.identity.equals(b.identity) && java.util.Objects.equals(a.state, b.state)
            && a.sourceToken == b.sourceToken
            && a.tileEntity == b.tileEntity
            && a.solidSupport == b.solidSupport
            && a.replaceable == b.replaceable;
    }

    private static boolean air(Actual value) {
        return value.identity.equals("minecraft:air") && !value.tileEntity;
    }

    private static boolean matches(Actual value, Placement target) {
        club.heiqi.qz_architect.core.content.SemanticValue state = target.target.interpretation == null ? target.state
            : target.target.interpretation.comparisonState();
        return value.identity.equals(target.identity) && state.equals(value.state)
            && value.tileEntity == target.tileEntity;
    }

    private boolean live() { return !closed && (player == null || player.valid.getAsBoolean()); }

    private static Outcome unchanged(String reason) {
        return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), reason);
    }

    @Override
    public Outcome execute(Action action) throws IOException {
        requireHost();
        if (!live()) return unchanged("当前施工玩家授权已失效，未发起写入");
        if (world.captureBlockSnapshots) return unchanged("世界正在捕获其他动作，未发起写入");
        if (action.operation == ConstructionCapability.Operation.ENTITY)
            return ForgeVehicleConstruction.accepts(action.target) ? ForgeVehicleConstruction.execute(world, action, chunks, this::live, vehicle, player == null ? null : player.profile)
                : ForgeEntityConstruction.execute(world, action, chunks, this::live);
        if (action.operation == ConstructionCapability.Operation.INVENTORY
            && club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(action.target.ref.partition))
            return ForgeVehicleConstruction.execute(world, action, chunks, this::live, vehicle, player == null ? null : player.profile);
        if (action.operation == ConstructionCapability.Operation.INVENTORY) {
            int[] p = position(action.target);
            if (!chunks.holds(p[0], p[2])) throw new IOException("库存动作必需区块未持有占用");
            return ForgeInventoryConstruction.execute(world, p, action, content, player == null ? null : player.profile.getId(), this::live);
        }
        if (action.force && mode != Mode.CREATIVE) throw new IOException("生存实例不得执行强制覆盖");
        boolean survival = mode == Mode.SURVIVAL, allAir = true;
        List<int[]> positions = new ArrayList<>();
        List<Block> blocks = new ArrayList<>();
        int[] metadata = new int[action.placements.size()];
        // 整组位置先准备完整，成员的邻接检查才能安全访问后续格位。
        for (Placement member : action.placements) {
            int[] p = position(member.target);
            for (int[] prior : positions)
                if (prior[0] == p[0] && prior[1] == p[1] && prior[2] == p[2]) throw new IOException("安装组包含重复格位");
            positions.add(p);
        }
        int prepared = 0;
        for (Placement member : action.placements) {
            int[] p = positions.get(prepared);
            if (!chunks.holds(p[0], p[2])) throw new IOException("动作必需区块未持有占用");
            Actual before = at(member.target, p);
            if (!same(before, member.expected)) return unchanged("现场已变化，未发起写入");
            allAir &= before.replaceable;
            if (survival && member.identity.equals("minecraft:air") && !matches(before, member))
                return unchanged("生存建造保留目标空气格现场，未发起写入");
            Interpretation intent = member.target.interpretation;
            String installation = intent == null ? member.identity : content.installationIdentity(intent);
            Block target = installation == null ? null : (Block) Block.blockRegistry.getObject(installation);
            if (target == null || !installation.equals(Block.blockRegistry.getNameForObject(target)))
                return unchanged("目标方块安装能力不可用：" + member.identity);
            int encoded = intent == null ? content.encode(member.identity, member.state) : content.encode(intent);
            if (encoded < 0) return unchanged("宿主不能编码目标语义姿态：" + member.identity);
            metadata[prepared++] = encoded;
            metadataStorage.require(installation, encoded);
            String installationProblem = intent == null
                ? target.hasTileEntity(encoded) == member.tileEntity ? "" : "目标附加状态与宿主安装能力不符"
                : content.installationProblem(intent, encoded, target.hasTileEntity(encoded));
            if (!installationProblem.isEmpty()) return unchanged(installationProblem);
            boolean chest = member.identity.equals("minecraft:chest")
                || member.identity.equals("minecraft:trapped_chest");
            if (survival && chest) {
                String pairing = ForgeChestInstallation.problem(action.placements, positions, member, p);
                if (!pairing.isEmpty()) return unchanged(pairing);
                // 组内成员由整体动作受理；组外旧箱继续保持完整。
                int[][] neighbors = { { p[0] - 1, p[2] }, { p[0] + 1, p[2] }, { p[0], p[2] - 1 }, { p[0], p[2] + 1 } };
                for (int[] neighbor : neighbors) {
                    chunks.acquire(neighbor[0], neighbor[1]);
                    if (world.getBlock(neighbor[0], p[1], neighbor[1]) == target
                        && !ForgeChestInstallation.contains(action.placements, positions, member.identity,
                            neighbor[0], p[1], neighbor[1]))
                        return unchanged("组外相邻箱体会受安装回调影响，保留现场");
                }
            }
            if (chest && before.identity.equals(member.identity)
                && !(world.getTileEntity(p[0], p[1], p[2]) instanceof TileEntityChest))
                return unchanged("箱体现场方块实体类型不支持");
            boolean configuration = before.identity.equals(member.identity)
                && (member.tileEntity && before.tileEntity || content.internalTileEntity(intent)
                    && world.getBlock(p[0], p[1], p[2]) == target && world.getTileEntity(p[0], p[1], p[2]) != null);
            if (!survival && !action.force && !matches(before, member) && !configuration && !air(before))
                return unchanged("现场主体冲突，未发起写入");
            if (!before.solidSupport) return unchanged("目标安装缺少支撑或放置条件，未发起写入");
            blocks.add(target);
        }
        // 宿主的可替换判定包含高草等正常放置空间；旧箱体和不可替换方块仍由整组保留。
        if (survival) {
            if (!allAir) return unchanged("生存安装组包含不可替换方块，保留整组现场");
        }
        if (club.heiqi.qz_architect.content.gregtech.GregTechContracts.BASIC_MACHINE.equals(action.identity)) {
            int[] p = positions.get(0);
            // 物品安装由内容适配器负责；成功、半写或回调异常都保留同一个更新归属。
            placement.configured(p[0], p[1], p[2]);
            return ForgeGregTechConstruction.execute(world, p, action, content, player == null ? null : player.profile.getId(), this::live);
        }
        boolean accepted = false;
        for (int i = 0; i < action.placements.size(); i++) {
            Placement member = action.placements.get(i);
            int[] p = positions.get(i);
            Actual before = at(member.target, p);
            // 前一个成员的宿主回调也可能改变后续格位；写入前再次核对可替换事实与观测凭证。
            if (survival && (!before.replaceable || !same(before, member.expected)))
                return accepted
                    ? new Outcome(
                        Disposition.UNKNOWN,
                        false,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        "安装期间成员被改变，保留现场，已扣材料不退")
                    : unchanged("写入前现场已变化，未发起写入");
            if (!survival && matches(before, member)) continue;
            // 创造配置保留当前 TE 与库存；组合安装完全部成员后统一通知，保护床的完整组成。
            boolean written;
            if (!survival && before.identity.equals(member.identity)
                && (member.tileEntity && before.tileEntity || content.internalTileEntity(member.target.interpretation)
                    && world.getBlock(p[0], p[1], p[2]) == blocks.get(i) && world.getTileEntity(p[0], p[1], p[2]) != null))
                written = placement.metadata(p[0], p[1], p[2], metadata[i]);
            else written = placement.place(p[0], p[1], p[2], blocks.get(i), metadata[i], ForgeBlockPlacement.Policy.INSTALL, null);
            if (!written) return accepted
                ? new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
                    "宿主只受理了部分组合安装动作，保留预扣")
                : unchanged("宿主未受理安装动作");
            accepted = true;
            // 受理回执即自身执行事实；世界后续变化由动态材料观察承担。
            if (written) {
                placement.metadata(p[0], p[1], p[2], metadata[i]);
                if (member.tileEntity) {
                    placement.configured(p[0], p[1], p[2]);
                    ForgeBlockInstallation.configure(
                    world.getTileEntity(p[0], p[1], p[2]),
                    (String) Block.blockRegistry.getNameForObject(blocks.get(i)),
                    member.state,
                    metadata[i]);
                }
            }
        }
        Throwable updateProblem = null;
        try {
            // 第二箱的 onBlockAdded 会改动第一箱方向；全组就位后统一恢复目标朝向。
            ForgeChestInstallation.orient(world, action.placements, positions, metadata);
            for (int i = 0; i < action.placements.size(); i++) {
                int[] p = positions.get(i);
                placement.notifyNeighbors(p[0], p[1], p[2], blocks.get(i), false);
            }
        } catch (RuntimeException error) {
            // 写入已受理，后续通知异常只附在回执上，不撤回自身执行记录或重新扣料。
            updateProblem = new IOException("安装已执行，宿主后续更新异常", error);
        }
        return new Outcome(Disposition.APPLIED, true, action.materials, action.returned, "", updateProblem);
    }

    private java.util.function.Consumer<Throwable> updateProblem = error -> {};

    @Override
    public void onUpdateProblem(java.util.function.Consumer<Throwable> listener) {
        updateProblem = java.util.Objects.requireNonNull(listener);
    }

    @Override
    public boolean flush(long deadline) throws IOException { return placement.flush(deadline); }

    @Override
    public boolean pendingUpdates() { return placement.pending(); }

    @Override
    public void shutdown() throws IOException { placement.shutdown(); }

    @Override
    public String diagnostics() { return placement.diagnostics(); }

    @Override
    public void release() {
        if (Thread.currentThread() != host) throw new IllegalStateException("区块释放必须在宿主线程");
        if (preparingWindow || placement.pending()) return;
        preparing = null;
        regions = Collections.emptyList();
        preparationProblem = "";
        chunks.close();
    }

    @Override
    public void close() {
        if (closed) return;
        RuntimeException failure = null;
        try { placement.close(); }
        catch (IOException error) { failure = new java.io.UncheckedIOException("建造世界更新收尾失败", error); }
        catch (RuntimeException error) { failure = error; }
        finally {
            vehicle.clear();
            preparingWindow = false;
            preparing = null;
            regions = Collections.emptyList();
            try { chunks.close(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        closed = true;
        if (failure != null) throw failure;
    }
}
