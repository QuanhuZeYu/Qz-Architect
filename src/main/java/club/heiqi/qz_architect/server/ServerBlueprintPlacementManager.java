package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor.Slot;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

/** 持有唯一的仅房主放置事务，并在服务端线程上推进它。 */
public final class ServerBlueprintPlacementManager {

    private static final int PREFLIGHT_PER_TICK = 8192;
    private static final int APPLY_PER_TICK = 2048;
    private static final int VERIFY_PER_TICK = 8192;
    private static final int ROLLBACK_PER_TICK = 2048;
    private static final int NOTIFY_PER_TICK = 8192;
    private static final ServerBlueprintPlacementManager INSTANCE = new ServerBlueprintPlacementManager();

    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final MinecraftTileEntityDataAdapter tileEntityAdapter = new MinecraftTileEntityDataAdapter();
    private boolean registered;
    private PlacementJob activeJob;

    private ServerBlueprintPlacementManager() {}

    public static ServerBlueprintPlacementManager getInstance() {
        return INSTANCE;
    }

    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    public void submit(EntityPlayerMP player, Request request) {
        Status scopeFailure = scopeFailure(player, request.getDimension());
        if (scopeFailure != null) {
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), scopeFailure, 0L);
            return;
        }
        if (activeJob != null) {
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.BUSY, 0L);
            return;
        }

        byte[] qzbp = request.getQzbp();
        // 受理点只认该玩家的生效上限（C2S 夹取结果）；从未提交过偏好的玩家回落服务端上限
        int effectiveLimit = ServerBlueprintLimitRegistry.getInstance().effectiveLimitFor(player);
        if (effectiveLimit <= 0 || qzbp.length > effectiveLimit) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: qzbp is {} bytes, above the effective blueprint"
                    + " limit {} (client preference clamped by the server maxQzbpBytes limit)",
                Long.valueOf(request.getRequestId()),
                Integer.valueOf(qzbp.length),
                Integer.valueOf(effectiveLimit));
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.BLUEPRINT_TOO_LARGE, 0L);
            return;
        }

        try {
            Blueprint blueprint = PlacementBlueprints.decode(qzbp, ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor cursor = new TransformedPlacementCursor(
                blueprint, request.getTransform(), stateAdapter);
            PlacementBounds bounds = PlacementBounds.at(
                request.getOriginX(),
                request.getOriginY(),
                request.getOriginZ(),
                cursor.getDimensions().getSizeX(),
                cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            WorldServer world = (WorldServer) player.worldObj;
            if (!allChunksLoaded(world, bounds)) {
                BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.CHUNK_UNLOADED, 0L);
                return;
            }
            activeJob = new PlacementJob(
                player,
                request,
                world,
                cursor,
                bounds,
                stateAdapter,
                tileEntityAdapter,
                PlacementModeAdapterFactory.forPlayer(player),
                new PlacementItemCostResolver());
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.ACCEPTED, 0L);
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: blueprint decoding blew the stack"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.MALFORMED_BLUEPRINT, 0L);
        } catch (BlueprintTooLargeException failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: exceeds the server decode budget"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.BLUEPRINT_TOO_LARGE, 0L);
        } catch (MalformedBlueprintException failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: malformed blueprint payload"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), Status.MALFORMED_BLUEPRINT, 0L);
        } catch (IOException | RuntimeException | LinkageError failure) {
            Status status = failure instanceof IllegalArgumentException
                ? Status.OUT_OF_BOUNDS
                : Status.BLUEPRINT_INVALID;
            QzArchitect.LOG.warn("Rejected blueprint placement request " + request.getRequestId(), failure);
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), status, 0L);
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || activeJob == null) {
            return;
        }
        activeJob.step();
        if (activeJob.isDone()) {
            activeJob = null;
        }
    }

    public void onServerStopping() {
        if (activeJob == null) {
            return;
        }
        activeJob.rollbackImmediatelyForServerStop();
        activeJob = null;
    }

    private static Status scopeFailure(EntityPlayerMP player, int requestedDimension) {
        if (player == null || player.mcServer == null) {
            return Status.OWNER_ONLY;
        }
        MinecraftServer server = player.mcServer;
        String owner = server.getServerOwner();
        if (!server.isSinglePlayer()
            || owner == null
            || !owner.equalsIgnoreCase(player.getCommandSenderName())) {
            return Status.OWNER_ONLY;
        }
        if (!(player.worldObj instanceof WorldServer)
            || player.dimension != requestedDimension
            || player.worldObj.provider == null
            || player.worldObj.provider.dimensionId != requestedDimension
            || player.isDead
            || server.getConfigurationManager() == null
            || !server.getConfigurationManager().playerEntityList.contains(player)) {
            return Status.WORLD_CHANGED;
        }
        return null;
    }

    private static boolean allChunksLoaded(WorldServer world, PlacementBounds bounds) {
        if (world == null || world.getChunkProvider() == null) {
            return false;
        }
        for (int chunkX = bounds.minChunkX(); chunkX <= bounds.maxChunkX(); chunkX++) {
            for (int chunkZ = bounds.minChunkZ(); chunkZ <= bounds.maxChunkZ(); chunkZ++) {
                if (!world.getChunkProvider().chunkExists(chunkX, chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static final class PlacementJob {

        private enum Stage {
            PREFLIGHT,
            SNAPSHOT,
            APPLY,
            FINALIZE,
            VERIFY,
            NOTIFY,
            ROLLBACK,
            ROLLBACK_FINALIZE,
            ROLLBACK_VERIFY,
            ROLLBACK_NOTIFY,
            DONE
        }

        private final EntityPlayerMP player;
        private final Request request;
        private final WorldServer world;
        private final PlacementBounds bounds;
        private final TransformedPlacementCursor cursor;
        private final LegacyBlockStateAdapter stateAdapter;
        private final MinecraftTileEntityDataAdapter tileEntityAdapter;
        private final PlacementModeAdapter modeAdapter;
        private final PlacementItemCostResolver itemCostResolver;
        private final List<OriginalBlockState> originals = new ArrayList<OriginalBlockState>();
        private final List<RequiredItemStack> requiredItems = new ArrayList<RequiredItemStack>();

        private Stage stage = Stage.PREFLIGHT;
        private Status failureStatus;
        private long positionIndex;
        private int originalIndex;
        private long changedBlocks;
        private boolean writesStarted;
        private boolean rollbackFailed;
        private long actionableSlots;

        private PlacementJob(
            EntityPlayerMP player,
            Request request,
            WorldServer world,
            TransformedPlacementCursor cursor,
            PlacementBounds bounds,
            LegacyBlockStateAdapter stateAdapter,
            MinecraftTileEntityDataAdapter tileEntityAdapter,
            PlacementModeAdapter modeAdapter,
            PlacementItemCostResolver itemCostResolver) {
            this.player = player;
            this.request = request;
            this.world = world;
            this.bounds = bounds;
            this.cursor = cursor;
            this.stateAdapter = stateAdapter;
            this.tileEntityAdapter = tileEntityAdapter;
            this.modeAdapter = modeAdapter;
            this.itemCostResolver = itemCostResolver;
        }

        private void step() {
            try {
                if (stage != Stage.ROLLBACK
                    && stage != Stage.ROLLBACK_FINALIZE
                    && stage != Stage.ROLLBACK_VERIFY
                    && stage != Stage.ROLLBACK_NOTIFY
                    && stage != Stage.DONE) {
                    Status scopeFailure = ServerBlueprintPlacementManager.scopeFailure(player, request.getDimension());
                    if (scopeFailure != null) {
                        fail(scopeFailure, null);
                        return;
                    }
                    if (player.worldObj != world) {
                        fail(Status.WORLD_CHANGED, null);
                        return;
                    }
                    if (!ServerBlueprintPlacementManager.allChunksLoaded(world, bounds)) {
                        fail(Status.CHUNK_UNLOADED, null);
                        return;
                    }
                }

                switch (stage) {
                    case PREFLIGHT:
                        preflight(PREFLIGHT_PER_TICK);
                        return;
                    case SNAPSHOT:
                        snapshot(PREFLIGHT_PER_TICK);
                        return;
                    case APPLY:
                        apply(APPLY_PER_TICK);
                        return;
                    case FINALIZE:
                        finalizeStates(APPLY_PER_TICK);
                        return;
                    case VERIFY:
                        verify(VERIFY_PER_TICK);
                        return;
                    case NOTIFY:
                        notifyChanges(NOTIFY_PER_TICK, true);
                        return;
                    case ROLLBACK:
                        rollback(ROLLBACK_PER_TICK);
                        return;
                    case ROLLBACK_FINALIZE:
                        finalizeRollback(ROLLBACK_PER_TICK);
                        return;
                    case ROLLBACK_VERIFY:
                        verifyRollback(VERIFY_PER_TICK);
                        return;
                    case ROLLBACK_NOTIFY:
                        notifyChanges(NOTIFY_PER_TICK, false);
                        return;
                    case DONE:
                        return;
                    default:
                        throw new AssertionError(stage);
                }
            } catch (StackOverflowError failure) {
                fail(Status.MALFORMED_BLUEPRINT, failure);
            } catch (RuntimeException | LinkageError failure) {
                fail(rejectionStatus(failure), failure);
            }
        }

        private static Status rejectionStatus(Throwable failure) {
            for (Throwable current = failure; current != null; current = current.getCause()) {
                if (current instanceof MalformedBlueprintException) {
                    return Status.MALFORMED_BLUEPRINT;
                }
            }
            return Status.PLACEMENT_FAILED;
        }

        private boolean isDone() {
            return stage == Stage.DONE;
        }

        private void preflight(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                Slot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    if (request.getMode() == PlacementMode.STRICT) {
                        fail(Status.UNSUPPORTED_TRANSFORM, null);
                        return;
                    }
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!world.blockExists(x, y, z)) {
                    fail(Status.CHUNK_UNLOADED, null);
                    return;
                }
                if (!request.isForce() && !world.isAirBlock(x, y, z)) {
                    fail(Status.CONFLICT, null);
                    return;
                }
                validateTileEntityData(slot);
                if (request.isForce() || !slot.getState().isEmpty()) {
                    if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                        fail(Status.ADVENTURE_DENIED, null);
                        return;
                    }
                    actionableSlots++;
                    try {
                        RequiredItemStack requiredItem =
                            itemCostResolver.resolve(desired(slot), slot.getTileEntityData());
                        // null 表示该位置没有物品形态：免费放置，无需求且不消耗
                        //（所有游戏模式一致）。
                        if (requiredItem != null) {
                            requiredItems.add(requiredItem);
                        }
                    } catch (IOException failure) {
                        throw new IllegalStateException("Could not resolve placement item cost", failure);
                    }
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                if (actionableSlots == 0L) {
                    fail(Status.NOTHING_PLACEABLE, null);
                    return;
                }
                InventoryVerdict inventoryVerdict = modeAdapter.preflightInventory(player, requiredItems);
                if (!inventoryVerdict.isSufficient()) {
                    QzArchitect.LOG.warn(
                        "Blueprint placement {} rejected for missing items: {}",
                        Long.valueOf(request.getRequestId()),
                        inventoryVerdict.getDescription());
                    fail(Status.NOT_ENOUGH_ITEMS, null);
                    return;
                }
                positionIndex = 0L;
                stage = Stage.SNAPSHOT;
            }
        }

        private void snapshot(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!world.blockExists(x, y, z)) {
                    fail(Status.CHUNK_UNLOADED, null);
                    return;
                }
                originals.add(OriginalBlockState.capture(world, x, y, z));
                Slot slot = slot(positionIndex);
                if (slot.isSupported() && !matchesDesired(slot, x, y, z, true)) {
                    changedBlocks++;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                stage = Stage.APPLY;
            }
        }

        private void apply(int budget) {
            writesStarted = true;
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                Slot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!world.blockExists(x, y, z)) {
                    fail(Status.CHUNK_UNLOADED, null);
                    return;
                }
                if (!request.isForce() && !world.isAirBlock(x, y, z)) {
                    fail(Status.CONFLICT, null);
                    return;
                }

                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!request.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                ResolvedState desired = desired(slot);
                TileEntityData desiredTileEntity = slot.getTileEntityData();
                Block currentBlock = world.getBlock(x, y, z);
                int currentMetadata = world.getBlockMetadata(x, y, z);
                if (currentBlock != desired.getBlock()
                    || currentMetadata != desired.getMetadata()
                    || !matchesTileEntity(x, y, z, desiredTileEntity)) {
                    if (currentBlock != desired.getBlock() || currentMetadata != desired.getMetadata()) {
                        world.setBlock(x, y, z, desired.getBlock(), desired.getMetadata(), 0);
                    }
                    if (world.getBlock(x, y, z) != desired.getBlock()) {
                        fail(Status.PLACEMENT_FAILED, null);
                        return;
                    }
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                stage = Stage.FINALIZE;
            }
        }

        private void finalizeStates(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                Slot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!request.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                ResolvedState desired = desired(slot);
                if (world.getBlock(x, y, z) != desired.getBlock()) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                if (world.getBlockMetadata(x, y, z) != desired.getMetadata()) {
                    world.setBlockMetadataWithNotify(x, y, z, desired.getMetadata(), 0);
                }
                TileEntityData desiredTileEntity = slot.getTileEntityData();
                if (modeAdapter.restoreTileEntityData(desired.getBlock(), desiredTileEntity)) {
                    if (!applyTileEntity(x, y, z, desiredTileEntity)
                        || !matches(world, x, y, z, desired, desiredTileEntity)) {
                        fail(Status.PLACEMENT_FAILED, null);
                        return;
                    }
                } else if (world.getBlock(x, y, z) != desired.getBlock()
                    || world.getBlockMetadata(x, y, z) != desired.getMetadata()) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                stage = Stage.VERIFY;
            }
        }

        private void verify(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                Slot slot = slot(positionIndex);
                boolean matches = slot.isSupported()
                    ? matchesDesired(slot, x, y, z, false)
                    : originals.get(Math.toIntExact(positionIndex)).matchesStable(world);
                if (!world.blockExists(x, y, z) || !matches) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                originalIndex = 0;
                stage = Stage.NOTIFY;
            }
        }

        private void rollback(int budget) {
            int processed = 0;
            while (originalIndex >= 0 && processed < budget) {
                OriginalBlockState original = originals.get(originalIndex--);
                try {
                    if (!original.restoreBlock(world)) {
                        rollbackFailed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    QzArchitect.LOG.error("Blueprint rollback threw at " + original.coordinates(), failure);
                }
                processed++;
            }
            if (originalIndex < 0) {
                originalIndex = originals.size() - 1;
                stage = Stage.ROLLBACK_FINALIZE;
            }
        }

        private void finalizeRollback(int budget) {
            int processed = 0;
            while (originalIndex >= 0 && processed < budget) {
                OriginalBlockState original = originals.get(originalIndex--);
                try {
                    if (!original.restoreData(world)) {
                        rollbackFailed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    QzArchitect.LOG.error("Blueprint rollback finalization threw at " + original.coordinates(), failure);
                }
                processed++;
            }
            if (originalIndex < 0) {
                originalIndex = 0;
                stage = Stage.ROLLBACK_VERIFY;
            }
        }

        private void verifyRollback(int budget) {
            int limit = Math.min(originals.size(), originalIndex + budget);
            while (originalIndex < limit) {
                OriginalBlockState original = originals.get(originalIndex++);
                try {
                    if (!original.matchesStable(world)) {
                        rollbackFailed = true;
                        QzArchitect.LOG.error("Blueprint rollback verification failed at " + original.coordinates());
                    }
                } catch (RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    QzArchitect.LOG.error("Blueprint rollback verification threw at " + original.coordinates(), failure);
                }
            }
            if (originalIndex == originals.size()) {
                originalIndex = 0;
                stage = Stage.ROLLBACK_NOTIFY;
            }
        }

        private void notifyChanges(int budget, boolean committed) {
            int limit = Math.min(originals.size(), originalIndex + budget);
            while (originalIndex < limit) {
                OriginalBlockState original = originals.get(originalIndex++);
                try {
                    if (world.getChunkProvider().chunkExists(original.x >> 4, original.z >> 4)) {
                        world.markBlockForUpdate(original.x, original.y, original.z);
                    } else if (!committed) {
                        rollbackFailed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    if (!committed) {
                        rollbackFailed = true;
                    }
                    QzArchitect.LOG.warn("Could not notify blueprint block update at " + original.coordinates(), failure);
                }
            }
            if (originalIndex != originals.size()) {
                return;
            }
            if (committed) {
                // 此点之后不再存在失败路径：consume 抛出的异常在内部被还原，
                // 并传播到 fail(PLACEMENT_FAILED) -> 回滚链。
                modeAdapter.consume(player, requiredItems);
                complete(Status.SUCCESS);
            } else {
                complete(rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus);
            }
        }

        private void fail(Status status, Throwable failure) {
            if (stage == Stage.DONE) {
                return;
            }
            if (failure != null) {
                QzArchitect.LOG.error("Blueprint placement job " + request.getRequestId() + " failed", failure);
            }
            if (stage == Stage.ROLLBACK
                || stage == Stage.ROLLBACK_FINALIZE
                || stage == Stage.ROLLBACK_VERIFY
                || stage == Stage.ROLLBACK_NOTIFY) {
                rollbackFailed = true;
                return;
            }
            failureStatus = status;
            if (!writesStarted) {
                complete(status);
                return;
            }
            originalIndex = originals.size() - 1;
            stage = Stage.ROLLBACK;
        }

        private void complete(Status status) {
            BlueprintPlacementNetwork.sendResult(player, request.getRequestId(), status, changedBlocks);
            stage = Stage.DONE;
        }

        private ResolvedState desired(Slot slot) {
            try {
                return stateAdapter.resolve(slot.getState());
            } catch (IOException failure) {
                throw new IllegalStateException("Transformed placement state cannot be resolved", failure);
            }
        }

        private boolean matchesDesired(Slot slot, int x, int y, int z, boolean exactTileEntity) {
            club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
            if (!request.isForce() && targetState.isEmpty()) {
                return world.isAirBlock(x, y, z) && world.getTileEntity(x, y, z) == null;
            }
            TileEntityData data = slot.getTileEntityData();
            ResolvedState target = desired(slot);
            return world.getBlock(x, y, z) == target.getBlock()
                && world.getBlockMetadata(x, y, z) == target.getMetadata()
                && (exactTileEntity
                    ? matchesTileEntity(x, y, z, data)
                    : (world.getTileEntity(x, y, z) != null) == (data != null));
        }

        private int worldX(long index) {
            return (int) ((long) bounds.minX() + cursor.localX(index));
        }

        private int worldY(long index) {
            return (int) ((long) bounds.minY() + cursor.localY(index));
        }

        private int worldZ(long index) {
            return (int) ((long) bounds.minZ() + cursor.localZ(index));
        }

        private void rollbackImmediatelyForServerStop() {
            if (!writesStarted) {
                stage = Stage.DONE;
                return;
            }
            boolean failed = false;
            for (int index = originals.size() - 1; index >= 0; index--) {
                OriginalBlockState original = originals.get(index);
                try {
                    if (!original.restoreBlock(world)) {
                        failed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error("Server-stop blueprint rollback threw at " + original.coordinates(), failure);
                }
            }
            for (int index = originals.size() - 1; index >= 0; index--) {
                OriginalBlockState original = originals.get(index);
                try {
                    if (!original.restoreData(world)) {
                        failed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error("Server-stop blueprint rollback finalization threw at "
                        + original.coordinates(), failure);
                }
            }
            for (OriginalBlockState original : originals) {
                try {
                    if (!original.matchesStable(world)) {
                        failed = true;
                    }
                    if (world.getChunkProvider().chunkExists(original.x >> 4, original.z >> 4)) {
                        world.markBlockForUpdate(original.x, original.y, original.z);
                    }
                } catch (RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error("Server-stop blueprint rollback verification threw at "
                        + original.coordinates(), failure);
                }
            }
            if (failed) {
                QzArchitect.LOG.error("Server-stop rollback for blueprint placement {} was incomplete",
                    Long.valueOf(request.getRequestId()));
            }
            stage = Stage.DONE;
        }

        private boolean matches(
            WorldServer world,
            int x,
            int y,
            int z,
            ResolvedState desired,
            TileEntityData tileEntityData) {
            return world.getBlock(x, y, z) == desired.getBlock()
                && world.getBlockMetadata(x, y, z) == desired.getMetadata()
                && matchesTileEntity(x, y, z, tileEntityData);
        }

        private Slot slot(long index) {
            try {
                return cursor.get(index);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not transform blueprint placement state", failure);
            }
        }

        private void validateTileEntityData(Slot slot) {
            try {
                TileEntityData data = slot.getTileEntityData();
                tileEntityAdapter.validate(data);
                ResolvedState state = desired(slot);
                if (data == null && state.getBlock().hasTileEntity(state.getMetadata())) {
                    throw new IllegalArgumentException("Blueprint omits required TileEntity NBT");
                }
            } catch (IOException failure) {
                throw new IllegalArgumentException("Blueprint TileEntity NBT is invalid", failure);
            }
        }

        private boolean applyTileEntity(int x, int y, int z, TileEntityData data) {
            try {
                return tileEntityAdapter.apply(world, x, y, z, data);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not apply blueprint TileEntity NBT", failure);
            }
        }

        private boolean matchesTileEntity(int x, int y, int z, TileEntityData data) {
            try {
                return tileEntityAdapter.matches(world, x, y, z, data);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not verify blueprint TileEntity NBT", failure);
            }
        }
    }

    private static final class OriginalBlockState {

        private final int x;
        private final int y;
        private final int z;
        private final Block block;
        private final int metadata;
        private final NBTTagCompound tileEntityNbt;

        private OriginalBlockState(
            int x,
            int y,
            int z,
            Block block,
            int metadata,
            NBTTagCompound tileEntityNbt) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.block = block;
            this.metadata = metadata;
            this.tileEntityNbt = tileEntityNbt;
        }

        private static OriginalBlockState capture(WorldServer world, int x, int y, int z) {
            Block block = world.getBlock(x, y, z);
            int metadata = world.getBlockMetadata(x, y, z);
            TileEntity tileEntity = world.getTileEntity(x, y, z);
            NBTTagCompound nbt = null;
            if (tileEntity != null) {
                nbt = new NBTTagCompound();
                tileEntity.writeToNBT(nbt);
            }
            return new OriginalBlockState(x, y, z, block, metadata, nbt);
        }

        private boolean restoreBlock(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
                return false;
            }
            if (world.getBlock(x, y, z) != block) {
                boolean changed = world.setBlock(x, y, z, block, metadata, 0);
                if (!changed && world.getBlock(x, y, z) != block) {
                    return false;
                }
            }
            return world.getBlock(x, y, z) == block;
        }

        private boolean restoreData(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4) || world.getBlock(x, y, z) != block) {
                return false;
            }
            if (world.getBlockMetadata(x, y, z) != metadata) {
                world.setBlockMetadataWithNotify(x, y, z, metadata, 0);
            }
            TileEntity current = world.getTileEntity(x, y, z);
            if (tileEntityNbt == null) {
                if (current != null) {
                    world.removeTileEntity(x, y, z);
                }
            } else {
                NBTTagCompound copy = copyNbt(tileEntityNbt);
                if (current == null) {
                    current = TileEntity.createAndLoadEntity(copy);
                    if (current == null) {
                        return false;
                    }
                    world.setTileEntity(x, y, z, current);
                } else {
                    current.readFromNBT(copy);
                    current.validate();
                }
                current.markDirty();
            }
            return matchesExact(world);
        }

        private boolean matchesExact(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)
                || world.getBlock(x, y, z) != block
                || world.getBlockMetadata(x, y, z) != metadata) {
                return false;
            }
            TileEntity current = world.getTileEntity(x, y, z);
            if (tileEntityNbt == null) {
                return current == null;
            }
            if (current == null) {
                return false;
            }
            NBTTagCompound currentNbt = new NBTTagCompound();
            current.writeToNBT(currentNbt);
            return tileEntityNbt.equals(currentNbt);
        }

        private boolean matchesStable(WorldServer world) {
            return world.getChunkProvider().chunkExists(x >> 4, z >> 4)
                && world.getBlock(x, y, z) == block
                && world.getBlockMetadata(x, y, z) == metadata
                && (world.getTileEntity(x, y, z) != null) == (tileEntityNbt != null);
        }

        private String coordinates() {
            return x + ", " + y + ", " + z;
        }

        private static NBTTagCompound copyNbt(NBTTagCompound nbt) {
            return (NBTTagCompound) nbt.copy();
        }
    }

}
