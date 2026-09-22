package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.state.BlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.state.BlockStateAdapters;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * Reads the registry identity and raw metadata of a block without client-only types.
 *
 * <p>语义变换、复合配对与 resolve 往返都依赖已注册的原版方块：纯 JUnit JVM 里
 * {@code Block.blockRegistry} 可访问但为空（方块注册要经 FML {@code GameData}，测试 JVM 没有
 * LaunchClassLoader；未注册时 resolve 会如实抛 {@code IOException}）。这些行为当前无自动化证据，
 * 需实机或带注册表的构建验证；纯 JVM 只覆盖非注册表方块的目录分类。
 */
public final class LegacyBlockStateAdapter implements PlacementStateResolver {

    private static final String LOWER = "lower";
    private static final String UPPER = "upper";
    private static final String FOOT = "foot";
    private static final String HEAD = "head";

    public static final class TransformResult {

        private static final TransformResult UNSUPPORTED = new TransformResult(null);
        private final BlueprintContent content;

        private TransformResult(BlueprintContent content) { this.content = content; }
        private static TransformResult supported(BlueprintState state, ComponentData blockEntity) {
            return new TransformResult(new BlueprintContent(state,
                blockEntity == null ? new ComponentData[0] : new ComponentData[] { blockEntity }));
        }
        public static TransformResult unsupported() { return UNSUPPORTED; }
        public boolean isSupported() { return content != null; }
        public BlueprintContent getContent() {
            if (!isSupported()) throw new IllegalStateException("Unsupported transform has no content");
            return content;
        }
        public BlueprintState getState() { return getContent().getState(); }
    }

    public static final class ResolvedState {

        private final Block block;
        private final int metadata;

        /**
         * 构造解析结果。
         *
         * <p><b>为什么是 public</b>：{@link PlacementStateResolver} 是公开端口，它的返回类型必须能被
         * 实现者构造——否则端口只是「只有本仓能实现的接口」。第三方实现（自定义方块语义）同样要能给出解析结果。
         * 本仓自带实现在 {@code LegacyBlockStateAdapter} 内有三处构造点（原版语义、插件接管、空态）。</p>
         *
         * <p><b>刻意不校验 {@code block} 非空</b>：{@code resolve} 契约允许返回 null（插件明确不支持），而纯 JVM 里
         * {@code Blocks.air} 也是 null——加 {@code requireNonNull} 会把「返回 null」变成抛 NPE，属行为变更（独立审查实测）。</p>
         */
        public ResolvedState(Block block, int metadata) {
            this.block = block;
            this.metadata = metadata;
        }

        public Block getBlock() {
            return block;
        }

        public int getMetadata() {
            return metadata;
        }
    }

    public BlueprintState read(World world, int x, int y, int z) throws IOException {
        Objects.requireNonNull(world, "world");
        if (world.isAirBlock(x, y, z)) {
            return BlueprintState.empty();
        }

        Block block = world.getBlock(x, y, z);
        if (block == null) {
            throw new IOException("World returned no block at a non-air position");
        }
        if (block == Blocks.air) {
            return BlueprintState.empty();
        }

        Object registryName = Block.blockRegistry.getNameForObject(block);
        if (registryName == null) {
            throw new IOException("Block has no Forge registry name");
        }

        ContentId blockId;
        try {
            blockId = ContentId.parse(registryName.toString());
        } catch (IllegalArgumentException exception) {
            throw new IOException("Block has a non-canonical Forge registry name: " + registryName, exception);
        }

        int metadata = world.getBlockMetadata(x, y, z);
        try {
            return captureState(world, x, y, z, blockId, block, metadata);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Block metadata is outside the supported 4-bit range: " + metadata, exception);
        }
    }

    /**
     * 解析一个蓝图状态（原版语义）。
     *
     * <p><b>插件优先</b>：本类是状态适配扩展点的<b>内置默认实现</b>
     * （扩展点见 {@code integration.minecraft.state.BlockStateAdapters}）——先问注册表里有没有插件
     * 按内容 ID 接管了这个状态，有就交给它；插件明确说不支持时如实回报 {@code null}
     * （<b>不</b>回落原版语义，否则"我接管这个 ID 但处理不了"会被静默变成"按原版放"）；
     * 只有<b>没有任何插件接管</b>时才走本类的原版语义。这样第三方插件能逐个 ID 扩展，
     * 而不会把其余方块一并接管掉。</p>
     *
     * <p><b>为什么原版语义不放进注册表</b>：它需要的是"注册表里任意方块"这一类无法预先枚举的输入，
     * 属兜底而非索引项；{@link club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry#registerFallback}
     * 的兜底槽位留给第三方（本类不占用它，避免"原版必须先注册才能工作"的隐式依赖）。</p>
     *
     * @param state 蓝图状态；空态解析为空气
     * @return 解析结果；插件或旧宿主不支持内容格式时为 {@code null}
     * @throws IOException 状态损坏，或没有插件接管且原版语义不成立
     */
    public ResolvedState resolve(BlueprintState state) throws IOException {
        Objects.requireNonNull(state, "state");
        if (!state.isEmpty()) {
            BlockStateAdapter.Result plugin = BlockStateAdapters.resolveIfRegistered(state);
            if (plugin != null) {
                return plugin.isSupported()
                    ? new ResolvedState(plugin.getBlock(), plugin.getMetadata())
                    : null;
            }
        }
        if (!state.isEmpty() && !LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return null;
        }
        return resolveVanilla(state);
    }

    /** 原版语义解析：本类的兜底路径，只处理没有插件接管的状态。 */
    private ResolvedState resolveVanilla(BlueprintState state) throws IOException {
        Objects.requireNonNull(state, "state");
        if (state.isEmpty()) {
            return new ResolvedState(Blocks.air, 0);
        }
        // 所有旧宿主解释共用门禁；公开 resolve 在进入此处前已优先查询插件。
        if (!LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            throw new IOException("Unsupported legacy state schema: " + state.getSchema());
        }
        StateValue metadataValue = property(state, LegacyBlockStateEncoding.LEGACY_METADATA);
        StateValue opaqueValue = property(state, LegacyBlockStateEncoding.ORIENTATION_OPAQUE);
        if (metadataValue == null || opaqueValue == null) {
            throw new IOException("Blueprint state does not contain canonical legacy metadata semantics: " + state);
        }
        if (metadataValue.getKind() != StateValue.Kind.INTEGER
            || opaqueValue.getKind() != StateValue.Kind.BOOLEAN
            || (!opaqueValue.getBoolean() && state.getPropertyCount() <= 2)) {
            throw new IOException("Blueprint state has invalid legacy metadata semantics");
        }
        int metadata = metadataValue.getInteger();
        if (metadata < 0 || metadata > 15) {
            throw new IOException("Blueprint legacy metadata is outside 0..15: " + metadata);
        }

        String registryName = state.getType().toString();
        if (!Block.blockRegistry.containsKey(registryName)) {
            throw new IOException("Blueprint block is not registered: " + registryName);
        }
        Object registered = Block.blockRegistry.getObject(registryName);
        if (!(registered instanceof Block) || registered == Blocks.air) {
            throw new IOException("Blueprint content state does not resolve to a non-air block: " + registryName);
        }
        Block block = (Block) registered;
        if (!opaqueValue.getBoolean()) {
            requireSemanticSchema(block, state);
            validateSemanticValues(block, state);
            metadata = encodeSemanticMetadata(block, state, metadata);
        } else if (state.getPropertyCount() != 2) {
            throw new IOException("Opaque legacy state must not carry transform semantics");
        }
        return new ResolvedState(block, metadata);
    }

    /**
     * 语义变换：把状态按正交变换映射到新姿态，或明确判为不可表达。
     *
     * <p><b>只处理原版语义</b>：变换的正确性依赖 {@link LegacyBlockStateEncoding} 那套语义属性
     * （朝向、轴、连接位等），而插件接管的内容 ID 是否带这些属性、如何变换，本类无从得知。
     * 因此插件提供的状态若没有原版语义，会在变换后落到"不可表达"（fail-closed、如实计数），
     * <b>不会</b>被错误地旋转成一个语义不同的方块。插件若要参与变换，需自行提供语义属性
     * 并声明 {@code LegacyBlockStateEncoding.SCHEMA} 的格式与版本——这是本层当前的明确边界。</p>
     */
    public TransformResult transform(BlueprintContent content, OrthogonalTransform transform) throws IOException {
        Objects.requireNonNull(content, "content");
        // 必须检查完整集合后再取原版组件，未知格式不能被丢掉或借 schema 声明绕过 NBT 校验。
        for (ComponentData component : content.getComponents()) {
            if (!MinecraftTileEntityDataAdapter.supports(component)) return TransformResult.unsupported();
            new MinecraftTileEntityDataAdapter().validate(component);
        }
        BlueprintState state = content.getState();
        ComponentData tileEntityData = content.getComponent(ComponentData.BLOCK_ENTITY);
        Objects.requireNonNull(transform, "transform");
        if (state.isEmpty()) {
            return TransformResult.supported(state, tileEntityData);
        }
        if (!LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return TransformResult.unsupported();
        }
        StateValue opaque = property(state, LegacyBlockStateEncoding.ORIENTATION_OPAQUE);
        if (opaque == null || opaque.getKind() != StateValue.Kind.BOOLEAN) {
            return TransformResult.unsupported();
        }
        ResolvedState source = resolveVanilla(state);
        if (opaque.getBoolean()) {
            if (VanillaBlockCatalog.canPassOpaque(source.getBlock(), source.getMetadata())) {
                return TransformResult.supported(state, tileEntityData);
            }
            return TransformResult.unsupported();
        }
        int rawMetadata = required(
            state,
            LegacyBlockStateEncoding.LEGACY_METADATA,
            StateValue.Kind.INTEGER).getInteger();
        if (source.getMetadata() != rawMetadata) {
            throw new IOException("Semantic state does not match its legacy metadata substrate: " + state.getType());
        }
        VanillaBlockCatalog.Kind sourceKind = VanillaBlockCatalog.kindOf(source.getBlock());
        StateValue sourceYaw = property(state, LegacyBlockStateEncoding.YAW);
        ComponentData validatedTileEntity = tileEntityData;
        if (sourceKind == VanillaBlockCatalog.Kind.SKULL) {
            Integer rotation = sourceYaw == null ? null : Integer.valueOf((int) sourceYaw.getDiscreteYawIndex());
            validatedTileEntity = MinecraftTileEntityDataAdapter.transformSkull(
                tileEntityData,
                rotation,
                rotation);
        }
        if (sourceKind == VanillaBlockCatalog.Kind.PISTON_HEAD
            || sourceKind == VanillaBlockCatalog.Kind.PISTON_BASE
                && required(state, LegacyBlockStateEncoding.EXTENDED, StateValue.Kind.BOOLEAN).getBoolean()) {
            return TransformResult.unsupported();
        }
        if (transform.isIdentity()) {
            return TransformResult.supported(state, validatedTileEntity);
        }
        BlueprintState transformed = transformSemanticState(source.getBlock(), state, transform);
        if (transformed == null) {
            return TransformResult.unsupported();
        }
        try {
            resolveVanilla(transformed);
            if (sourceKind == VanillaBlockCatalog.Kind.SKULL) {
                StateValue targetYaw = property(transformed, LegacyBlockStateEncoding.YAW);
                validatedTileEntity = MinecraftTileEntityDataAdapter.transformSkull(
                    tileEntityData,
                    sourceYaw == null ? null : Integer.valueOf((int) sourceYaw.getDiscreteYawIndex()),
                    targetYaw == null ? null : Integer.valueOf((int) targetYaw.getDiscreteYawIndex()));
            }
        } catch (IOException exception) {
            return TransformResult.unsupported();
        }
        return TransformResult.supported(transformed, validatedTileEntity);
    }

    public int[] compositePartnerOffset(BlueprintState state) throws IOException {
        // 关系未知不等于空内容；游标继续交给 transform 报告该格不可表达。
        if (state.isEmpty() || !LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) return null;
        ResolvedState resolved = resolveVanilla(state);
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(resolved.getBlock());
        if (kind == VanillaBlockCatalog.Kind.DOOR || kind == VanillaBlockCatalog.Kind.DOUBLE_PLANT) {
            String part = required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).getToken();
            return new int[] { 0, UPPER.equals(part) ? -1 : 1, 0 };
        }
        if (kind == VanillaBlockCatalog.Kind.BED) {
            StateValue.Direction facing = required(
                state,
                LegacyBlockStateEncoding.FACING,
                StateValue.Kind.DIRECTION).getDirection();
            boolean head = HEAD.equals(required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).getToken());
            return directionOffset(head ? opposite(facing) : facing);
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_BASE) {
            if (!required(state, LegacyBlockStateEncoding.EXTENDED, StateValue.Kind.BOOLEAN).getBoolean()) return null;
            return directionOffset(required(
                state,
                LegacyBlockStateEncoding.FACING,
                StateValue.Kind.DIRECTION).getDirection());
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_HEAD) {
            return directionOffset(opposite(required(
                state,
                LegacyBlockStateEncoding.FACING,
                StateValue.Kind.DIRECTION).getDirection()));
        }
        return null;
    }

    /** {@inheritDoc} 液体判据来自方块材质（核心不写 MC 方块类名单）。 */
    @Override
    public boolean isLiquid(ResolvedState state) {
        if (state == null || state.getBlock() == null) {
            return false;
        }
        return state.getBlock().getMaterial() != null && state.getBlock().getMaterial().isLiquid();
    }

    /**
     * <b>有限装配组的显式 kind 白名单</b>（Q14）：只收门 / 双层植物 / 床，活塞一律返回 null。
     *
     * <p><b>为什么不能复用 {@code compositePartnerOffset != null}</b>：它对伸出活塞底座与活塞头也返回
     * 偏移，而 {@code transform} 对活塞头无条件、对伸出底座按 EXTENDED 拒绝——按偏移收组会给活塞建出
     * <b>必然整组失败</b>的组，白占段配额、白报失败。活塞有限支持属 2D。</p>
     *
     * @param state 源蓝图状态
     * @return 目标局部坐标下的伙伴偏移（源坐标下，尚未变换）；非白名单成员返回 null
     */
    public int[] finiteGroupPartnerOffset(BlueprintState state) throws IOException {
        if (state.isEmpty() || !LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return null;
        }
        ResolvedState resolved = resolveVanilla(state);
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(resolved.getBlock());
        if (kind != VanillaBlockCatalog.Kind.DOOR
            && kind != VanillaBlockCatalog.Kind.DOUBLE_PLANT
            && kind != VanillaBlockCatalog.Kind.BED) {
            return null;
        }
        return compositePartnerOffset(state);
    }

    /**
     * @return 该状态是否是所在有限组的规范锚点（下半 / 脚部，{@code metadata & 8 == 0}）
     *
     * <p>与 {@link PlacementItemCostResolver} 的收费半场判据同源（那条判据是私有的，因此由本适配器把
     * 它折进组描述，核心不直接调用平台的私有静态方法）。</p>
     */
    public boolean isCanonicalGroupAnchor(BlueprintState state) throws IOException {
        if (state.isEmpty() || !LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return false;
        }
        return (resolveVanilla(state).getMetadata() & 8) == 0;
    }

    public boolean isCompatibleCompositePair(BlueprintState first, BlueprintState second) throws IOException {
        if (first.isEmpty() || second.isEmpty()
            || !LegacyBlockStateEncoding.SCHEMA.equals(first.getSchema())
            || !LegacyBlockStateEncoding.SCHEMA.equals(second.getSchema())) {
            return false;
        }
        ResolvedState firstResolved = resolveVanilla(first);
        ResolvedState secondResolved = resolveVanilla(second);
        VanillaBlockCatalog.Kind firstKind = VanillaBlockCatalog.kindOf(firstResolved.getBlock());
        VanillaBlockCatalog.Kind secondKind = VanillaBlockCatalog.kindOf(secondResolved.getBlock());
        if (firstKind == VanillaBlockCatalog.Kind.DOOR || firstKind == VanillaBlockCatalog.Kind.DOUBLE_PLANT) {
            return firstKind == secondKind
                && first.getType().equals(second.getType())
                && !required(first, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).equals(
                    required(second, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN))
                && compatibleProperty(first, second, LegacyBlockStateEncoding.FACING)
                && compatibleProperty(first, second, LegacyBlockStateEncoding.HINGE_RIGHT)
                && compatibleProperty(first, second, LegacyBlockStateEncoding.UPRIGHT);
        }
        if (firstKind == VanillaBlockCatalog.Kind.BED) {
            return secondKind == VanillaBlockCatalog.Kind.BED
                && !required(first, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).equals(
                    required(second, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN))
                && compatibleProperty(first, second, LegacyBlockStateEncoding.FACING)
                && compatibleProperty(first, second, LegacyBlockStateEncoding.UPRIGHT);
        }
        if (firstKind == VanillaBlockCatalog.Kind.PISTON_BASE
            || firstKind == VanillaBlockCatalog.Kind.PISTON_HEAD) {
            boolean firstIsBase = firstKind == VanillaBlockCatalog.Kind.PISTON_BASE;
            if (firstIsBase && secondKind != VanillaBlockCatalog.Kind.PISTON_HEAD
                || !firstIsBase && secondKind != VanillaBlockCatalog.Kind.PISTON_BASE) return false;
            BlueprintState base = firstIsBase ? first : second;
            BlueprintState head = firstIsBase ? second : first;
            Block baseBlock = firstIsBase ? firstResolved.getBlock() : secondResolved.getBlock();
            return required(base, LegacyBlockStateEncoding.EXTENDED, StateValue.Kind.BOOLEAN).getBoolean()
                && compatibleProperty(base, head, LegacyBlockStateEncoding.FACING)
                && required(head, LegacyBlockStateEncoding.STICKY, StateValue.Kind.BOOLEAN).getBoolean()
                    == (baseBlock == Blocks.sticky_piston);
        }
        return false;
    }

    private static BlueprintState captureState(
        World world,
        int x,
        int y,
        int z,
        ContentId blockId,
        Block block,
        int metadata) {
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(block);
        if (kind == VanillaBlockCatalog.Kind.ROTATED_PILLAR && (metadata & 12) != 12) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.AXIS },
                new StateValue[] { StateValue.axis(pillarAxis(metadata)) });
        }
        if (kind == VanillaBlockCatalog.Kind.STAIRS) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] { StateValue.direction(stairsFacing(metadata)), StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.DOOR) {
            int combined = ((BlockDoor) block).func_150012_g(world, x, y, z);
            return semantic(blockId, metadata,
                new ContentId[] {
                    LegacyBlockStateEncoding.FACING,
                    LegacyBlockStateEncoding.HINGE_RIGHT,
                    LegacyBlockStateEncoding.PART,
                    LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.direction(doorFacing(combined & 3)),
                    StateValue.booleanValue((combined & 16) != 0),
                    StateValue.token((metadata & 8) != 0 ? UPPER : LOWER),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.DOUBLE_PLANT) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.PART, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.token((metadata & 8) != 0 ? UPPER : LOWER),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.DISPENSER) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (facing != null) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING },
                    new StateValue[] { StateValue.direction(facing) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.HOPPER) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (facing != null && facing != StateValue.Direction.UP) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING },
                    new StateValue[] { StateValue.direction(facing) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_FACING) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (isHorizontal(facing)) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                    new StateValue[] { StateValue.direction(facing), StateValue.direction(StateValue.Direction.UP) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_DIRECTION) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.direction(horizontalDirection(metadata & 3)),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.WALL_FACING) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (isHorizontal(facing)) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                    new StateValue[] { StateValue.direction(facing), StateValue.direction(StateValue.Direction.UP) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.STANDING_YAW) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW },
                new StateValue[] {
                    StateValue.direction(StateValue.Direction.UP),
                    StateValue.discreteYaw(16L, metadata & 15) });
        }
        if (kind == VanillaBlockCatalog.Kind.TORCH_ATTACHMENT) {
            StateValue.Direction support = torchSupport(metadata & 7);
            if (support != null) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING },
                    new StateValue[] { StateValue.direction(support) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.BUTTON_ATTACHMENT) {
            StateValue.Direction support = buttonSupport(metadata & 7);
            if (support != null) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING },
                    new StateValue[] { StateValue.direction(support) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.TRAPDOOR) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.direction(trapdoorSupport(metadata & 3)),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.SLAB) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] { StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.QUARTZ_AXIS && metadata >= 2 && metadata <= 4) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.AXIS },
                new StateValue[] { StateValue.axis(quartzAxis(metadata)) });
        }
        if (kind == VanillaBlockCatalog.Kind.ANVIL_AXIS) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.AXIS, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.axis((metadata & 1) == 0 ? StateValue.Axis.Z : StateValue.Axis.X),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.VINE_ATTACHMENTS) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.ATTACHMENTS, LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.directionSet(vineDirectionMask(metadata)),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.RAIL) {
            int shape = block == Blocks.rail ? metadata : metadata & 7;
            if (shape >= 0 && shape <= (block == Blocks.rail ? 9 : 5)) {
                return semantic(blockId, metadata,
                    new ContentId[] {
                        LegacyBlockStateEncoding.ASCENDING,
                        LegacyBlockStateEncoding.CONNECTIONS,
                        LegacyBlockStateEncoding.UPRIGHT },
                    new StateValue[] {
                        StateValue.direction(railAscending(shape)),
                        StateValue.directionSet(railConnections(shape)),
                        StateValue.direction(StateValue.Direction.UP) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.BED) {
            return semantic(blockId, metadata,
                new ContentId[] {
                    LegacyBlockStateEncoding.FACING,
                    LegacyBlockStateEncoding.OCCUPIED,
                    LegacyBlockStateEncoding.PART,
                    LegacyBlockStateEncoding.UPRIGHT },
                new StateValue[] {
                    StateValue.direction(horizontalDirection(metadata & 3)),
                    StateValue.booleanValue((metadata & 4) != 0),
                    StateValue.token((metadata & 8) != 0 ? HEAD : FOOT),
                    StateValue.direction(StateValue.Direction.UP) });
        }
        if (kind == VanillaBlockCatalog.Kind.LEVER) {
            boolean powered = (metadata & 8) != 0;
            int orientation = metadata & 7;
            return semantic(blockId, metadata,
                new ContentId[] {
                    LegacyBlockStateEncoding.LEAN,
                    LegacyBlockStateEncoding.SUPPORT },
                new StateValue[] {
                    StateValue.direction(leverLean(orientation, powered)),
                    StateValue.direction(leverSupport(orientation)) });
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_BASE) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (facing != null) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.EXTENDED, LegacyBlockStateEncoding.FACING },
                    new StateValue[] {
                        StateValue.booleanValue((metadata & 8) != 0),
                        StateValue.direction(facing) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_HEAD) {
            StateValue.Direction facing = forgeFacing(metadata & 7);
            if (facing != null) {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.STICKY },
                    new StateValue[] {
                        StateValue.direction(facing),
                        StateValue.booleanValue((metadata & 8) != 0) });
            }
        }
        if (kind == VanillaBlockCatalog.Kind.PORTAL_AXIS && (metadata == 1 || metadata == 2)) {
            return semantic(blockId, metadata,
                new ContentId[] { LegacyBlockStateEncoding.AXIS },
                new StateValue[] { StateValue.axis(metadata == 1 ? StateValue.Axis.Z : StateValue.Axis.X) });
        }
        if (kind == VanillaBlockCatalog.Kind.HUGE_MUSHROOM && metadata >= 1 && metadata <= 10) {
            return semantic(blockId, metadata,
                new ContentId[] { metadata == 10
                    ? LegacyBlockStateEncoding.AXIS
                    : LegacyBlockStateEncoding.SKIN_FACES },
                new StateValue[] { metadata == 10
                    ? StateValue.axis(StateValue.Axis.Y)
                    : StateValue.directionSet(mushroomSkinFaces(metadata)) });
        }
        if (kind == VanillaBlockCatalog.Kind.SKULL && metadata >= 1 && metadata <= 5) {
            if (metadata == 1) {
                Integer rotation = readSkullRotation(world, x, y, z);
                if (rotation != null) {
                    return semantic(blockId, metadata,
                        new ContentId[] { LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW },
                        new StateValue[] {
                            StateValue.direction(StateValue.Direction.UP),
                            StateValue.discreteYaw(16L, rotation.intValue()) });
                }
            } else {
                return semantic(blockId, metadata,
                    new ContentId[] { LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT },
                    new StateValue[] {
                        StateValue.direction(forgeFacing(metadata)),
                        StateValue.direction(StateValue.Direction.UP) });
            }
        }
        return LegacyBlockStateEncoding.opaque(blockId, metadata);
    }

    private static BlueprintState transformSemanticState(
        Block block,
        BlueprintState state,
        OrthogonalTransform transform) throws IOException {
        ContentId[] keys = state.getPropertyKeys();
        StateValue[] values = state.getPropertyValues();
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(block);
        for (int index = 0; index < values.length; index++) {
            StateValue value = values[index];
            if (value.getKind() == StateValue.Kind.DIRECTION) {
                values[index] = StateValue.direction(transform.transformDirection(value.getDirection()));
            } else if (value.getKind() == StateValue.Kind.AXIS) {
                values[index] = StateValue.axis(transform.transformAxis(value.getAxis()));
            } else if (value.getKind() == StateValue.Kind.DIRECTION_SET) {
                values[index] = StateValue.directionSet(transform.transformDirectionMask(value.getDirectionMask()));
            } else if (LegacyBlockStateEncoding.HINGE_RIGHT.equals(keys[index]) && transform.determinant() < 0) {
                values[index] = StateValue.booleanValue(!value.getBoolean());
            } else if (value.getKind() == StateValue.Kind.DISCRETE_YAW) {
                try {
                    values[index] = StateValue.discreteYaw(
                        value.getDiscreteYawStepCount(),
                        transform.transformDiscreteYaw(value.getDiscreteYawStepCount(), value.getDiscreteYawIndex()));
                } catch (IllegalArgumentException exception) {
                    return null;
                }
            }
        }
        BlueprintState transformed = BlueprintState.content(state.getSchema(), state.getType(), keys, values);
        StateValue upright = property(transformed, LegacyBlockStateEncoding.UPRIGHT);
        if (upright != null) {
            StateValue.Direction vertical = upright.getDirection();
            if (kind == VanillaBlockCatalog.Kind.STAIRS
                || kind == VanillaBlockCatalog.Kind.SLAB
                || kind == VanillaBlockCatalog.Kind.TRAPDOOR) {
                if (vertical != StateValue.Direction.UP && vertical != StateValue.Direction.DOWN) {
                    return null;
                }
            } else if (vertical != StateValue.Direction.UP) {
                return null;
            }
        }
        StateValue facing = property(transformed, LegacyBlockStateEncoding.FACING);
        if (facing != null) {
            StateValue.Direction direction = facing.getDirection();
            if ((kind == VanillaBlockCatalog.Kind.HORIZONTAL_FACING
                || kind == VanillaBlockCatalog.Kind.HORIZONTAL_DIRECTION
                || kind == VanillaBlockCatalog.Kind.WALL_FACING
                || kind == VanillaBlockCatalog.Kind.STAIRS
                || kind == VanillaBlockCatalog.Kind.DOOR
                || kind == VanillaBlockCatalog.Kind.TRAPDOOR
                || kind == VanillaBlockCatalog.Kind.BED
                || kind == VanillaBlockCatalog.Kind.SKULL)
                && !isHorizontal(direction)) {
                return null;
            }
            if (kind == VanillaBlockCatalog.Kind.HOPPER && direction == StateValue.Direction.UP) {
                return null;
            }
            if (kind == VanillaBlockCatalog.Kind.TORCH_ATTACHMENT && direction == StateValue.Direction.UP) {
                return null;
            }
            if (kind == VanillaBlockCatalog.Kind.BUTTON_ATTACHMENT && !isHorizontal(direction)) {
                return null;
            }
        }
        StateValue axis = property(transformed, LegacyBlockStateEncoding.AXIS);
        if (kind == VanillaBlockCatalog.Kind.ANVIL_AXIS && axis != null && axis.getAxis() == StateValue.Axis.Y) {
            return null;
        }
        if (kind == VanillaBlockCatalog.Kind.PORTAL_AXIS && axis != null && axis.getAxis() == StateValue.Axis.Y) {
            return null;
        }
        if (kind == VanillaBlockCatalog.Kind.HUGE_MUSHROOM
            && axis != null && axis.getAxis() != StateValue.Axis.Y) {
            return null;
        }
        StateValue attachments = property(transformed, LegacyBlockStateEncoding.ATTACHMENTS);
        if (attachments != null && (attachments.getDirectionMask() & 3) != 0) {
            return null;
        }
        StateValue connections = property(transformed, LegacyBlockStateEncoding.CONNECTIONS);
        if (connections != null && (connections.getDirectionMask() & 3) != 0) {
            return null;
        }
        return transformed;
    }

    private static int encodeSemanticMetadata(Block block, BlueprintState state, int original) throws IOException {
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(block);
        StateValue axis = property(state, LegacyBlockStateEncoding.AXIS);
        if (kind == VanillaBlockCatalog.Kind.ROTATED_PILLAR && axis != null) {
            return original & 3 | pillarBits(axis.getAxis());
        }
        StateValue facingValue = property(state, LegacyBlockStateEncoding.FACING);
        StateValue uprightValue = property(state, LegacyBlockStateEncoding.UPRIGHT);
        if (kind == VanillaBlockCatalog.Kind.STAIRS && facingValue != null && uprightValue != null) {
            int half = uprightValue.getDirection() == StateValue.Direction.DOWN ? (original ^ 4) & 4 : original & 4;
            return half | stairsBits(facingValue.getDirection());
        }
        if (kind == VanillaBlockCatalog.Kind.DOOR && facingValue != null) {
            boolean upper = isPart(state, UPPER);
            if (upper) {
                StateValue hinge = required(state, LegacyBlockStateEncoding.HINGE_RIGHT, StateValue.Kind.BOOLEAN);
                return original & 14 | (hinge.getBoolean() ? 1 : 0);
            }
            return original & 12 | doorBits(facingValue.getDirection());
        }
        if (kind == VanillaBlockCatalog.Kind.DOUBLE_PLANT) {
            required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return original;
        }
        if (facingValue != null) {
            StateValue.Direction facing = facingValue.getDirection();
            if (kind == VanillaBlockCatalog.Kind.DISPENSER || kind == VanillaBlockCatalog.Kind.HOPPER) {
                return original & 8 | facing.getCode();
            }
            if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_FACING) {
                return original & 8 | facing.getCode();
            }
            if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_DIRECTION) {
                return original & 12 | horizontalDirectionBits(facing);
            }
            if (kind == VanillaBlockCatalog.Kind.WALL_FACING) {
                return original & 8 | facing.getCode();
            }
            if (kind == VanillaBlockCatalog.Kind.TORCH_ATTACHMENT) {
                return original & 8 | torchBits(facing);
            }
            if (kind == VanillaBlockCatalog.Kind.BUTTON_ATTACHMENT) {
                return original & 8 | buttonBits(facing);
            }
            if (kind == VanillaBlockCatalog.Kind.TRAPDOOR && uprightValue != null) {
                int half = uprightValue.getDirection() == StateValue.Direction.DOWN
                    ? (original ^ 8) & 8
                    : original & 8;
                return half | original & 4 | trapdoorBits(facing);
            }
        }
        if (kind == VanillaBlockCatalog.Kind.STANDING_YAW) {
            StateValue yaw = required(state, LegacyBlockStateEncoding.YAW, StateValue.Kind.DISCRETE_YAW);
            if (yaw.getDiscreteYawStepCount() != 16L) {
                throw new IOException("Standing sign yaw must have 16 steps");
            }
            return (int) yaw.getDiscreteYawIndex();
        }
        if (kind == VanillaBlockCatalog.Kind.SLAB && uprightValue != null) {
            int half = uprightValue.getDirection() == StateValue.Direction.DOWN
                ? (original ^ 8) & 8
                : original & 8;
            return original & 7 | half;
        }
        if (kind == VanillaBlockCatalog.Kind.QUARTZ_AXIS && axis != null) {
            return quartzBits(axis.getAxis());
        }
        if (kind == VanillaBlockCatalog.Kind.ANVIL_AXIS && axis != null) {
            return original & 14 | (axis.getAxis() == StateValue.Axis.X ? 1 : 0);
        }
        if (kind == VanillaBlockCatalog.Kind.VINE_ATTACHMENTS) {
            StateValue attachments = required(
                state,
                LegacyBlockStateEncoding.ATTACHMENTS,
                StateValue.Kind.DIRECTION_SET);
            return vineBits(attachments.getDirectionMask());
        }
        if (kind == VanillaBlockCatalog.Kind.RAIL) {
            StateValue ascending = required(state, LegacyBlockStateEncoding.ASCENDING, StateValue.Kind.DIRECTION);
            StateValue connections = required(state, LegacyBlockStateEncoding.CONNECTIONS, StateValue.Kind.DIRECTION_SET);
            int shape = railShape(connections.getDirectionMask(), ascending.getDirection());
            if (block != Blocks.rail && shape > 5) {
                throw new IOException("Powered rail variants cannot encode curved shapes");
            }
            return block == Blocks.rail ? shape : original & 8 | shape;
        }
        if (kind == VanillaBlockCatalog.Kind.BED && facingValue != null) {
            StateValue occupied = required(state, LegacyBlockStateEncoding.OCCUPIED, StateValue.Kind.BOOLEAN);
            String part = required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).getToken();
            return horizontalDirectionBits(facingValue.getDirection())
                | (occupied.getBoolean() ? 4 : 0)
                | (HEAD.equals(part) ? 8 : 0);
        }
        if (kind == VanillaBlockCatalog.Kind.LEVER) {
            StateValue support = required(state, LegacyBlockStateEncoding.SUPPORT, StateValue.Kind.DIRECTION);
            StateValue lean = required(state, LegacyBlockStateEncoding.LEAN, StateValue.Kind.DIRECTION);
            boolean powered = (original & 8) != 0;
            return leverOrientation(support.getDirection(), lean.getDirection(), powered) | (powered ? 8 : 0);
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_BASE && facingValue != null) {
            StateValue extended = required(state, LegacyBlockStateEncoding.EXTENDED, StateValue.Kind.BOOLEAN);
            return facingValue.getDirection().getCode() | (extended.getBoolean() ? 8 : 0);
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_HEAD && facingValue != null) {
            StateValue sticky = required(state, LegacyBlockStateEncoding.STICKY, StateValue.Kind.BOOLEAN);
            return facingValue.getDirection().getCode() | (sticky.getBoolean() ? 8 : 0);
        }
        if (kind == VanillaBlockCatalog.Kind.PORTAL_AXIS && axis != null) {
            if (axis.getAxis() == StateValue.Axis.Z) return 1;
            if (axis.getAxis() == StateValue.Axis.X) return 2;
            throw new IOException("Portal normal axis must be horizontal");
        }
        if (kind == VanillaBlockCatalog.Kind.HUGE_MUSHROOM) {
            if (axis != null) {
                if (axis.getAxis() != StateValue.Axis.Y) {
                    throw new IOException("Huge mushroom stem belt axis must remain Y");
                }
                return 10;
            }
            StateValue skinFaces = required(
                state,
                LegacyBlockStateEncoding.SKIN_FACES,
                StateValue.Kind.DIRECTION_SET);
            return mushroomMetadata(skinFaces.getDirectionMask());
        }
        if (kind == VanillaBlockCatalog.Kind.SKULL) {
            StateValue yaw = property(state, LegacyBlockStateEncoding.YAW);
            if (yaw != null) return 1;
            if (facingValue != null && isHorizontal(facingValue.getDirection())) {
                return facingValue.getDirection().getCode();
            }
            throw new IOException("Skull orientation is not representable");
        }
        throw new IOException("No semantic metadata codec for block " + state.getType());
    }

    private static void requireSemanticSchema(Block block, BlueprintState state) throws IOException {
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(block);
        if (kind == VanillaBlockCatalog.Kind.ROTATED_PILLAR) {
            requireExactKeys(state, LegacyBlockStateEncoding.AXIS);
            required(state, LegacyBlockStateEncoding.AXIS, StateValue.Kind.AXIS);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.STAIRS) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.DOOR) {
            requireExactKeys(
                state,
                LegacyBlockStateEncoding.FACING,
                LegacyBlockStateEncoding.HINGE_RIGHT,
                LegacyBlockStateEncoding.PART,
                LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.HINGE_RIGHT, StateValue.Kind.BOOLEAN);
            StateValue part = required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN);
            if (!LOWER.equals(part.getToken()) && !UPPER.equals(part.getToken())) {
                throw new IOException("Door part must be lower or upper");
            }
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.DOUBLE_PLANT) {
            requireExactKeys(state, LegacyBlockStateEncoding.PART, LegacyBlockStateEncoding.UPRIGHT);
            StateValue part = required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN);
            if (!LOWER.equals(part.getToken()) && !UPPER.equals(part.getToken())) {
                throw new IOException("Double plant part must be lower or upper");
            }
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.DISPENSER || kind == VanillaBlockCatalog.Kind.HOPPER) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_FACING) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.HORIZONTAL_DIRECTION
            || kind == VanillaBlockCatalog.Kind.WALL_FACING
            || kind == VanillaBlockCatalog.Kind.TRAPDOOR) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.STANDING_YAW) {
            requireExactKeys(state, LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.YAW, StateValue.Kind.DISCRETE_YAW);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.TORCH_ATTACHMENT
            || kind == VanillaBlockCatalog.Kind.BUTTON_ATTACHMENT) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.SLAB) {
            requireExactKeys(state, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.QUARTZ_AXIS) {
            requireExactKeys(state, LegacyBlockStateEncoding.AXIS);
            required(state, LegacyBlockStateEncoding.AXIS, StateValue.Kind.AXIS);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.ANVIL_AXIS) {
            requireExactKeys(state, LegacyBlockStateEncoding.AXIS, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.AXIS, StateValue.Kind.AXIS);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.VINE_ATTACHMENTS) {
            requireExactKeys(state, LegacyBlockStateEncoding.ATTACHMENTS, LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.ATTACHMENTS, StateValue.Kind.DIRECTION_SET);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.RAIL) {
            requireExactKeys(
                state,
                LegacyBlockStateEncoding.ASCENDING,
                LegacyBlockStateEncoding.CONNECTIONS,
                LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.ASCENDING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.CONNECTIONS, StateValue.Kind.DIRECTION_SET);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.BED) {
            requireExactKeys(
                state,
                LegacyBlockStateEncoding.FACING,
                LegacyBlockStateEncoding.OCCUPIED,
                LegacyBlockStateEncoding.PART,
                LegacyBlockStateEncoding.UPRIGHT);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.OCCUPIED, StateValue.Kind.BOOLEAN);
            required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN);
            required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.LEVER) {
            requireExactKeys(state, LegacyBlockStateEncoding.LEAN, LegacyBlockStateEncoding.SUPPORT);
            required(state, LegacyBlockStateEncoding.LEAN, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.SUPPORT, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_BASE) {
            requireExactKeys(state, LegacyBlockStateEncoding.EXTENDED, LegacyBlockStateEncoding.FACING);
            required(state, LegacyBlockStateEncoding.EXTENDED, StateValue.Kind.BOOLEAN);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.PISTON_HEAD) {
            requireExactKeys(state, LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.STICKY);
            required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
            required(state, LegacyBlockStateEncoding.STICKY, StateValue.Kind.BOOLEAN);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.PORTAL_AXIS) {
            requireExactKeys(state, LegacyBlockStateEncoding.AXIS);
            required(state, LegacyBlockStateEncoding.AXIS, StateValue.Kind.AXIS);
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.HUGE_MUSHROOM) {
            if (property(state, LegacyBlockStateEncoding.AXIS) != null) {
                requireExactKeys(state, LegacyBlockStateEncoding.AXIS);
                required(state, LegacyBlockStateEncoding.AXIS, StateValue.Kind.AXIS);
            } else {
                requireExactKeys(state, LegacyBlockStateEncoding.SKIN_FACES);
                required(state, LegacyBlockStateEncoding.SKIN_FACES, StateValue.Kind.DIRECTION_SET);
            }
            return;
        }
        if (kind == VanillaBlockCatalog.Kind.SKULL) {
            if (property(state, LegacyBlockStateEncoding.YAW) != null) {
                requireExactKeys(state, LegacyBlockStateEncoding.UPRIGHT, LegacyBlockStateEncoding.YAW);
                required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
                required(state, LegacyBlockStateEncoding.YAW, StateValue.Kind.DISCRETE_YAW);
            } else {
                requireExactKeys(state, LegacyBlockStateEncoding.FACING, LegacyBlockStateEncoding.UPRIGHT);
                required(state, LegacyBlockStateEncoding.FACING, StateValue.Kind.DIRECTION);
                required(state, LegacyBlockStateEncoding.UPRIGHT, StateValue.Kind.DIRECTION);
            }
            return;
        }
        throw new IOException("Block has no Qz semantic transform codec: " + state.getType());
    }

    private static void validateSemanticValues(Block block, BlueprintState state) throws IOException {
        VanillaBlockCatalog.Kind kind = VanillaBlockCatalog.kindOf(block);
        StateValue upright = property(state, LegacyBlockStateEncoding.UPRIGHT);
        if (upright != null) {
            StateValue.Direction direction = upright.getDirection();
            boolean reversibleHalf = kind == VanillaBlockCatalog.Kind.STAIRS
                || kind == VanillaBlockCatalog.Kind.SLAB
                || kind == VanillaBlockCatalog.Kind.TRAPDOOR;
            if (reversibleHalf) {
                if (direction != StateValue.Direction.UP && direction != StateValue.Direction.DOWN) {
                    throw new IOException("Block half normal must be vertical: " + state.getType());
                }
            } else if (direction != StateValue.Direction.UP) {
                throw new IOException("Block requires an upright vertical axis: " + state.getType());
            }
        }
        StateValue facing = property(state, LegacyBlockStateEncoding.FACING);
        if (facing != null) {
            StateValue.Direction direction = facing.getDirection();
            if ((kind == VanillaBlockCatalog.Kind.HORIZONTAL_FACING
                || kind == VanillaBlockCatalog.Kind.HORIZONTAL_DIRECTION
                || kind == VanillaBlockCatalog.Kind.WALL_FACING
                || kind == VanillaBlockCatalog.Kind.STAIRS
                || kind == VanillaBlockCatalog.Kind.DOOR
                || kind == VanillaBlockCatalog.Kind.TRAPDOOR
                || kind == VanillaBlockCatalog.Kind.BED
                || kind == VanillaBlockCatalog.Kind.SKULL
                || kind == VanillaBlockCatalog.Kind.BUTTON_ATTACHMENT)
                && !isHorizontal(direction)) {
                throw new IOException("Block facing must be horizontal: " + state.getType());
            }
            if (kind == VanillaBlockCatalog.Kind.HOPPER && direction == StateValue.Direction.UP) {
                throw new IOException("Hopper cannot face up");
            }
            if (kind == VanillaBlockCatalog.Kind.TORCH_ATTACHMENT && direction == StateValue.Direction.UP) {
                throw new IOException("Torch cannot be supported from above");
            }
        }
        StateValue axis = property(state, LegacyBlockStateEncoding.AXIS);
        if (kind == VanillaBlockCatalog.Kind.ANVIL_AXIS && axis.getAxis() == StateValue.Axis.Y) {
            throw new IOException("Anvil axis must be horizontal");
        }
        if (kind == VanillaBlockCatalog.Kind.PORTAL_AXIS && axis.getAxis() == StateValue.Axis.Y) {
            throw new IOException("Portal normal axis must be horizontal");
        }
        if (kind == VanillaBlockCatalog.Kind.HUGE_MUSHROOM
            && axis != null && axis.getAxis() != StateValue.Axis.Y) {
            throw new IOException("Huge mushroom stem belt axis must remain Y");
        }
        if (kind == VanillaBlockCatalog.Kind.BED) {
            StateValue occupied = required(state, LegacyBlockStateEncoding.OCCUPIED, StateValue.Kind.BOOLEAN);
            String part = required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).getToken();
            if (occupied.getBoolean()) throw new IOException("Occupied beds cannot be copied as a stable structure");
            if (!FOOT.equals(part) && !HEAD.equals(part)) throw new IOException("Bed part must be foot or head");
        }
        if (kind == VanillaBlockCatalog.Kind.LEVER) {
            boolean powered = (required(
                state,
                LegacyBlockStateEncoding.LEGACY_METADATA,
                StateValue.Kind.INTEGER).getInteger() & 8) != 0;
            leverOrientation(
                required(state, LegacyBlockStateEncoding.SUPPORT, StateValue.Kind.DIRECTION).getDirection(),
                required(state, LegacyBlockStateEncoding.LEAN, StateValue.Kind.DIRECTION).getDirection(),
                powered);
        }
        StateValue attachments = property(state, LegacyBlockStateEncoding.ATTACHMENTS);
        if (attachments != null && (attachments.getDirectionMask() & 3) != 0) {
            throw new IOException("Vine metadata cannot encode vertical attachments");
        }
        StateValue connections = property(state, LegacyBlockStateEncoding.CONNECTIONS);
        if (connections != null && (connections.getDirectionMask() & 3) != 0) {
            throw new IOException("Rail connections must be horizontal");
        }
        StateValue ascending = property(state, LegacyBlockStateEncoding.ASCENDING);
        if (ascending != null
            && ascending.getDirection() != StateValue.Direction.DOWN
            && !isHorizontal(ascending.getDirection())) {
            throw new IOException("Rail ascending direction must be horizontal or DOWN for flat");
        }
        StateValue yaw = property(state, LegacyBlockStateEncoding.YAW);
        if (yaw != null && yaw.getDiscreteYawStepCount() != 16L) {
            throw new IOException("Standing sign yaw must have 16 steps");
        }
    }

    private static void requireExactKeys(BlueprintState state, ContentId... semanticKeys) throws IOException {
        int expected = semanticKeys.length + 2;
        if (state.getPropertyCount() != expected) {
            throw new IOException("Semantic state has an unexpected property count: " + state);
        }
        for (ContentId key : semanticKeys) {
            if (property(state, key) == null) {
                throw new IOException("Semantic state is missing property: " + key);
            }
        }
        if (property(state, LegacyBlockStateEncoding.LEGACY_METADATA) == null
            || property(state, LegacyBlockStateEncoding.ORIENTATION_OPAQUE) == null) {
            throw new IOException("Semantic state is missing its legacy round-trip substrate");
        }
    }

    private static BlueprintState semantic(
        ContentId blockId,
        int metadata,
        ContentId[] keys,
        StateValue[] values) {
        return LegacyBlockStateEncoding.semantic(blockId, metadata, keys, values);
    }

    private static StateValue property(BlueprintState state, ContentId key) {
        for (int index = 0; index < state.getPropertyCount(); index++) {
            if (key.equals(state.getPropertyKey(index))) {
                return state.getPropertyValue(index);
            }
        }
        return null;
    }

    private static StateValue required(BlueprintState state, ContentId key, StateValue.Kind kind) throws IOException {
        StateValue value = property(state, key);
        if (value == null || value.getKind() != kind) {
            throw new IOException("Blueprint semantic property is missing or has the wrong type: " + key);
        }
        return value;
    }

    private static boolean isPart(BlueprintState state, String token) throws IOException {
        return token.equals(required(state, LegacyBlockStateEncoding.PART, StateValue.Kind.TOKEN).getToken());
    }

    private static StateValue.Axis pillarAxis(int metadata) {
        switch (metadata & 12) {
            case 0: return StateValue.Axis.Y;
            case 4: return StateValue.Axis.X;
            case 8: return StateValue.Axis.Z;
            default: throw new IllegalArgumentException("Pillar metadata has no semantic axis");
        }
    }

    private static int pillarBits(StateValue.Axis axis) {
        switch (axis) {
            case Y: return 0;
            case X: return 4;
            case Z: return 8;
            default: throw new AssertionError(axis);
        }
    }

    private static StateValue.Direction stairsFacing(int metadata) {
        switch (metadata & 3) {
            case 0: return StateValue.Direction.EAST;
            case 1: return StateValue.Direction.WEST;
            case 2: return StateValue.Direction.SOUTH;
            case 3: return StateValue.Direction.NORTH;
            default: throw new AssertionError();
        }
    }

    private static int stairsBits(StateValue.Direction direction) throws IOException {
        switch (direction) {
            case EAST: return 0;
            case WEST: return 1;
            case SOUTH: return 2;
            case NORTH: return 3;
            default: throw new IOException("Stair facing is not horizontal: " + direction);
        }
    }

    private static StateValue.Direction doorFacing(int metadata) {
        switch (metadata & 3) {
            case 0: return StateValue.Direction.WEST;
            case 1: return StateValue.Direction.NORTH;
            case 2: return StateValue.Direction.EAST;
            case 3: return StateValue.Direction.SOUTH;
            default: throw new AssertionError();
        }
    }

    private static int doorBits(StateValue.Direction direction) throws IOException {
        switch (direction) {
            case WEST: return 0;
            case NORTH: return 1;
            case EAST: return 2;
            case SOUTH: return 3;
            default: throw new IOException("Door facing is not horizontal: " + direction);
        }
    }

    private static StateValue.Direction horizontalDirection(int metadata) {
        switch (metadata & 3) {
            case 0: return StateValue.Direction.SOUTH;
            case 1: return StateValue.Direction.WEST;
            case 2: return StateValue.Direction.NORTH;
            case 3: return StateValue.Direction.EAST;
            default: throw new AssertionError();
        }
    }

    private static int horizontalDirectionBits(StateValue.Direction direction) throws IOException {
        switch (direction) {
            case SOUTH: return 0;
            case WEST: return 1;
            case NORTH: return 2;
            case EAST: return 3;
            default: throw new IOException("Direction metadata facing is not horizontal: " + direction);
        }
    }

    private static StateValue.Direction torchSupport(int metadata) {
        switch (metadata) {
            case 1: return StateValue.Direction.WEST;
            case 2: return StateValue.Direction.EAST;
            case 3: return StateValue.Direction.NORTH;
            case 4: return StateValue.Direction.SOUTH;
            case 5: return StateValue.Direction.DOWN;
            default: return null;
        }
    }

    private static int torchBits(StateValue.Direction support) throws IOException {
        switch (support) {
            case WEST: return 1;
            case EAST: return 2;
            case NORTH: return 3;
            case SOUTH: return 4;
            case DOWN: return 5;
            default: throw new IOException("Torch support direction is not representable: " + support);
        }
    }

    private static StateValue.Direction buttonSupport(int metadata) {
        return metadata >= 1 && metadata <= 4 ? torchSupport(metadata) : null;
    }

    private static int buttonBits(StateValue.Direction support) throws IOException {
        int bits = torchBits(support);
        if (bits == 5) {
            throw new IOException("Button support direction must be horizontal");
        }
        return bits;
    }

    private static StateValue.Direction trapdoorSupport(int metadata) {
        switch (metadata & 3) {
            case 0: return StateValue.Direction.SOUTH;
            case 1: return StateValue.Direction.NORTH;
            case 2: return StateValue.Direction.EAST;
            case 3: return StateValue.Direction.WEST;
            default: throw new AssertionError();
        }
    }

    private static int trapdoorBits(StateValue.Direction support) throws IOException {
        switch (support) {
            case SOUTH: return 0;
            case NORTH: return 1;
            case EAST: return 2;
            case WEST: return 3;
            default: throw new IOException("Trapdoor support direction is not horizontal: " + support);
        }
    }

    private static StateValue.Axis quartzAxis(int metadata) {
        switch (metadata) {
            case 2: return StateValue.Axis.Y;
            case 3: return StateValue.Axis.X;
            case 4: return StateValue.Axis.Z;
            default: throw new IllegalArgumentException("Quartz metadata has no pillar axis");
        }
    }

    private static int quartzBits(StateValue.Axis axis) {
        switch (axis) {
            case Y: return 2;
            case X: return 3;
            case Z: return 4;
            default: throw new AssertionError(axis);
        }
    }

    private static int vineDirectionMask(int metadata) {
        int mask = 0;
        if ((metadata & 1) != 0) mask |= 1 << StateValue.Direction.SOUTH.getCode();
        if ((metadata & 2) != 0) mask |= 1 << StateValue.Direction.WEST.getCode();
        if ((metadata & 4) != 0) mask |= 1 << StateValue.Direction.NORTH.getCode();
        if ((metadata & 8) != 0) mask |= 1 << StateValue.Direction.EAST.getCode();
        return mask;
    }

    private static int vineBits(int mask) throws IOException {
        if ((mask & 3) != 0) {
            throw new IOException("Vine metadata cannot encode vertical attachments");
        }
        int metadata = 0;
        if ((mask & 1 << StateValue.Direction.SOUTH.getCode()) != 0) metadata |= 1;
        if ((mask & 1 << StateValue.Direction.WEST.getCode()) != 0) metadata |= 2;
        if ((mask & 1 << StateValue.Direction.NORTH.getCode()) != 0) metadata |= 4;
        if ((mask & 1 << StateValue.Direction.EAST.getCode()) != 0) metadata |= 8;
        return metadata;
    }

    private static int railConnections(int shape) {
        switch (shape) {
            case 0:
            case 4:
            case 5:
                return directionBits(StateValue.Direction.NORTH, StateValue.Direction.SOUTH);
            case 1:
            case 2:
            case 3:
                return directionBits(StateValue.Direction.WEST, StateValue.Direction.EAST);
            case 6:
                return directionBits(StateValue.Direction.SOUTH, StateValue.Direction.EAST);
            case 7:
                return directionBits(StateValue.Direction.SOUTH, StateValue.Direction.WEST);
            case 8:
                return directionBits(StateValue.Direction.NORTH, StateValue.Direction.WEST);
            case 9:
                return directionBits(StateValue.Direction.NORTH, StateValue.Direction.EAST);
            default:
                throw new IllegalArgumentException("Unknown rail shape: " + shape);
        }
    }

    private static StateValue.Direction railAscending(int shape) {
        switch (shape) {
            case 2: return StateValue.Direction.EAST;
            case 3: return StateValue.Direction.WEST;
            case 4: return StateValue.Direction.NORTH;
            case 5: return StateValue.Direction.SOUTH;
            default: return StateValue.Direction.DOWN;
        }
    }

    private static int railShape(int connections, StateValue.Direction ascending) throws IOException {
        if (ascending != StateValue.Direction.DOWN) {
            if (connections == directionBits(StateValue.Direction.WEST, StateValue.Direction.EAST)) {
                if (ascending == StateValue.Direction.EAST) return 2;
                if (ascending == StateValue.Direction.WEST) return 3;
            }
            if (connections == directionBits(StateValue.Direction.NORTH, StateValue.Direction.SOUTH)) {
                if (ascending == StateValue.Direction.NORTH) return 4;
                if (ascending == StateValue.Direction.SOUTH) return 5;
            }
            throw new IOException("Ascending rail direction does not match its connection axis");
        }
        if (connections == directionBits(StateValue.Direction.NORTH, StateValue.Direction.SOUTH)) return 0;
        if (connections == directionBits(StateValue.Direction.WEST, StateValue.Direction.EAST)) return 1;
        if (connections == directionBits(StateValue.Direction.SOUTH, StateValue.Direction.EAST)) return 6;
        if (connections == directionBits(StateValue.Direction.SOUTH, StateValue.Direction.WEST)) return 7;
        if (connections == directionBits(StateValue.Direction.NORTH, StateValue.Direction.WEST)) return 8;
        if (connections == directionBits(StateValue.Direction.NORTH, StateValue.Direction.EAST)) return 9;
        throw new IOException("Rail connection set is not representable");
    }

    private static int directionBits(StateValue.Direction first, StateValue.Direction second) {
        return 1 << first.getCode() | 1 << second.getCode();
    }

    private static StateValue.Direction leverSupport(int orientation) {
        switch (orientation) {
            case 0:
            case 7: return StateValue.Direction.UP;
            case 1: return StateValue.Direction.WEST;
            case 2: return StateValue.Direction.EAST;
            case 3: return StateValue.Direction.NORTH;
            case 4: return StateValue.Direction.SOUTH;
            case 5:
            case 6: return StateValue.Direction.DOWN;
            default: throw new IllegalArgumentException("Unknown lever orientation: " + orientation);
        }
    }

    private static StateValue.Direction leverLean(int orientation, boolean powered) {
        StateValue.Direction off;
        switch (orientation) {
            case 0:
            case 6: off = StateValue.Direction.EAST; break;
            case 1:
            case 2:
            case 3:
            case 4: off = StateValue.Direction.UP; break;
            case 5:
            case 7: off = StateValue.Direction.SOUTH; break;
            default: throw new IllegalArgumentException("Unknown lever orientation: " + orientation);
        }
        return powered ? opposite(off) : off;
    }

    private static int leverOrientation(
        StateValue.Direction support,
        StateValue.Direction lean,
        boolean powered) throws IOException {
        for (int orientation = 0; orientation < 8; orientation++) {
            if (leverSupport(orientation) == support && leverLean(orientation, powered) == lean) {
                return orientation;
            }
        }
        throw new IOException("Lever support and handle lean are not representable");
    }

    private static int mushroomSkinFaces(int metadata) {
        int mask = 1 << StateValue.Direction.UP.getCode();
        if (metadata >= 1 && metadata <= 3) mask |= 1 << StateValue.Direction.NORTH.getCode();
        if (metadata >= 7 && metadata <= 9) mask |= 1 << StateValue.Direction.SOUTH.getCode();
        if (metadata == 1 || metadata == 4 || metadata == 7) mask |= 1 << StateValue.Direction.WEST.getCode();
        if (metadata == 3 || metadata == 6 || metadata == 9) mask |= 1 << StateValue.Direction.EAST.getCode();
        return mask;
    }

    private static int mushroomMetadata(int mask) throws IOException {
        for (int metadata = 1; metadata <= 9; metadata++) {
            if (mushroomSkinFaces(metadata) == mask) return metadata;
        }
        throw new IOException("Huge mushroom skin face set is not representable");
    }

    private static Integer readSkullRotation(World world, int x, int y, int z) {
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) return null;
        NBTTagCompound nbt = new NBTTagCompound();
        tileEntity.writeToNBT(nbt);
        if (!nbt.hasKey("id", 8) || !"Skull".equals(nbt.getString("id")) || !nbt.hasKey("Rot", 1)) {
            return null;
        }
        int rotation = nbt.getByte("Rot") & 255;
        return rotation <= 15 ? Integer.valueOf(rotation) : null;
    }

    private static StateValue.Direction opposite(StateValue.Direction direction) {
        switch (direction) {
            case DOWN: return StateValue.Direction.UP;
            case UP: return StateValue.Direction.DOWN;
            case NORTH: return StateValue.Direction.SOUTH;
            case SOUTH: return StateValue.Direction.NORTH;
            case WEST: return StateValue.Direction.EAST;
            case EAST: return StateValue.Direction.WEST;
            default: throw new AssertionError(direction);
        }
    }

    private static int[] directionOffset(StateValue.Direction direction) {
        switch (direction) {
            case DOWN: return new int[] { 0, -1, 0 };
            case UP: return new int[] { 0, 1, 0 };
            case NORTH: return new int[] { 0, 0, -1 };
            case SOUTH: return new int[] { 0, 0, 1 };
            case WEST: return new int[] { -1, 0, 0 };
            case EAST: return new int[] { 1, 0, 0 };
            default: throw new AssertionError(direction);
        }
    }

    private static StateValue.Direction forgeFacing(int code) {
        return code < 0 || code > 5 ? null : StateValue.Direction.fromCode(code);
    }

    private static boolean isHorizontal(StateValue.Direction direction) {
        return direction == StateValue.Direction.NORTH
            || direction == StateValue.Direction.SOUTH
            || direction == StateValue.Direction.WEST
            || direction == StateValue.Direction.EAST;
    }

    private static boolean compatibleProperty(BlueprintState first, BlueprintState second, ContentId key) {
        StateValue firstValue = property(first, key);
        StateValue secondValue = property(second, key);
        return firstValue == null && secondValue == null
            || firstValue != null && firstValue.equals(secondValue);
    }
}
