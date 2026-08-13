package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.client.capture.AtomicBlueprintStore;
import club.heiqi.qz_architect.client.capture.CapturePreview;
import club.heiqi.qz_architect.client.capture.CapturePreviewSession;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.screen.BlueprintNameScreen;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork.CaptureCall;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.uilib.ui.screen.UiScreenManager;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.chunk.Chunk;

/** Owns the client-only two-corner selection and synchronous blueprint capture flow. */
public final class ClientBlueprintCaptureController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
        .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
        .withZone(ZoneOffset.UTC);

    private final Minecraft minecraft;
    private final KeyBinding firstCornerKey = new KeyBinding(
        "key.qz_architect.capture.first",
        Keyboard.KEY_NONE,
        "key.categories.qz_architect");
    private final KeyBinding secondCornerKey = new KeyBinding(
        "key.qz_architect.capture.second",
        Keyboard.KEY_NONE,
        "key.categories.qz_architect");
    private final KeyBinding placementKey = new KeyBinding(
        "key.qz_architect.placement.open",
        Keyboard.KEY_NONE,
        "key.categories.qz_architect");
    private final Runnable openPlacement;
    private final AtomicBlueprintStore store;
    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final MinecraftTileEntityDataAdapter tileEntityAdapter = new MinecraftTileEntityDataAdapter();

    private WorldClient selectionWorld;
    private int selectionDimension;
    private int firstX;
    private int firstY;
    private int firstZ;
    private final CapturePreviewSession previewSession = new CapturePreviewSession();
    private boolean firstKeyWasPressed;
    private boolean secondKeyWasPressed;
    private boolean placementKeyWasPressed;
    private long nextRequestId = 1L;
    private long pendingRequestId;
    private CaptureCall pendingCapture;
    private CaptureIdentity pendingIdentity;
    private WorldClient pendingWorld;
    private int pendingDimension;

    public ClientBlueprintCaptureController(Minecraft minecraft, Runnable openPlacement) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        this.openPlacement = Objects.requireNonNull(openPlacement, "openPlacement");
        store = new AtomicBlueprintStore(minecraft.mcDataDir);
    }

    public void register() {
        ClientRegistry.registerKeyBinding(firstCornerKey);
        ClientRegistry.registerKeyBinding(secondCornerKey);
        ClientRegistry.registerKeyBinding(placementKey);
        FMLCommonHandler.instance().bus().register(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        WorldClient world = minecraft.theWorld;
        if (selectionWorld != null
            && (selectionWorld != world || world == null || selectionDimension != world.provider.dimensionId)) {
            clearSelection();
        }

        boolean firstPressed = firstCornerKey.getIsKeyPressed();
        boolean secondPressed = secondCornerKey.getIsKeyPressed();
        boolean placementPressed = placementKey.getIsKeyPressed();
        boolean firstEdge = firstPressed && !firstKeyWasPressed;
        boolean secondEdge = secondPressed && !secondKeyWasPressed;
        boolean placementEdge = placementPressed && !placementKeyWasPressed;
        firstKeyWasPressed = firstPressed;
        secondKeyWasPressed = secondPressed;
        placementKeyWasPressed = placementPressed;

        if (world == null || minecraft.thePlayer == null || minecraft.currentScreen != null) {
            return;
        }
        if (hasKeyConflict() && (firstEdge || secondEdge || placementEdge)) {
            notifyPlayer("qz_architect.capture.keys_conflict");
            return;
        }
        if (firstEdge) {
            if (previewSession.isActive()) {
                cancelPreview();
            } else {
                setFirstCorner(world);
            }
        } else if (secondEdge) {
            if (previewSession.isActive()) {
                confirmPreview(world);
            } else {
                enterPreview(world);
            }
        } else if (placementEdge) {
            clearSelection();
            openPlacement.run();
        }
    }

    public boolean hasPreviewFor(WorldClient world) {
        return previewSession.isActive()
            && world != null
            && world.provider != null
            && previewSession.getPreview().belongsTo(world, world.provider.dimensionId);
    }

    public CaptureRegion getPreviewRegion() {
        return previewSession.getPreview() == null ? null : previewSession.getPreview().getRegion();
    }

    private void setFirstCorner(WorldClient world) {
        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }
        selectionWorld = world;
        selectionDimension = world.provider.dimensionId;
        firstX = hit.blockX;
        firstY = hit.blockY;
        firstZ = hit.blockZ;
        previewSession.clear();
        notifyPlayer("qz_architect.capture.first_set", firstX, firstY, firstZ);
    }

    private void enterPreview(WorldClient world) {
        if (selectionWorld == null) {
            notifyPlayer("qz_architect.capture.first_missing");
            return;
        }
        if (selectionWorld != world || selectionDimension != world.provider.dimensionId) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }

        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }

        try {
            CaptureRegion region = CaptureRegion.between(
                firstX,
                firstY,
                firstZ,
                hit.blockX,
                hit.blockY,
                hit.blockZ);
            previewSession.begin(new CapturePreview(world, world.provider.dimensionId, region));
            notifyPlayer("qz_architect.capture.preview_ready", region.sizeX(), region.sizeY(), region.sizeZ());
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not create blueprint capture preview", failure);
            notifyPlayer("qz_architect.capture.failed");
        }
    }

    private void confirmPreview(final WorldClient world) {
        CapturePreview currentPreview = previewSession.getPreview();
        if (currentPreview == null) {
            return;
        }
        if (!currentPreview.belongsTo(world, world.provider.dimensionId)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        final CaptureRegion region = currentPreview.getRegion();
        final int dimension = world.provider.dimensionId;

        if (pendingCapture != null) {
            notifyPlayer("qz_architect.capture.server_pending");
            return;
        }
        final CaptureIdentity identity = CaptureIdentity.create();
        final String defaultName = BlueprintNameRules.defaultName(identity.displayTime);
        UiScreenManager.getInstance().enqueue(new Runnable() {

            @Override
            public void run() {
                if (minecraft.currentScreen != null) {
                    return;
                }
                minecraft.displayGuiScreen(new BlueprintNameScreen(
                    null,
                    defaultName,
                    I18n.format("qz_architect.name.use_default"),
                    new BlueprintNameScreen.NameCallback() {

                        @Override
                        public void onConfirm(String name) {
                            dispatchNamedCapture(world, region, dimension, identity, name);
                        }

                        @Override
                        public void onSkip() {
                            dispatchNamedCapture(world, region, dimension, identity, defaultName);
                        }
                    }));
            }
        });
    }

    private void captureLocally(
        final WorldClient world,
        final CaptureRegion region,
        CaptureIdentity identity,
        String name) {
        Path saved;
        try {
            if (!allChunksLoaded(world, region)) {
                notifyPlayer("qz_architect.capture.chunk_unloaded");
                return;
            }

            final BlueprintHeader header = new BlueprintHeader(
                new ContentId(QzArchitect.MODID, "capture/" + identity.token),
                name,
                region.sizeX(),
                region.sizeY(),
                region.sizeZ());
            DenseBlueprintCellSource source = new DenseBlueprintCellSource(
                header,
                new DenseBlueprintCellSource.LocalStateSource() {

                    @Override
                    public BlueprintState get(long x, long y, long z) throws IOException {
                        return stateAdapter.read(world, region.worldX(x), region.worldY(y), region.worldZ(z));
                    }
                },
                new DenseBlueprintCellSource.LocalTileEntitySource() {

                    @Override
                    public club.heiqi.qz_architect.blueprint.model.TileEntityData get(long x, long y, long z)
                        throws IOException {
                        return tileEntityAdapter.capture(
                            world,
                            region.worldX(x),
                            region.worldY(y),
                            region.worldZ(z));
                    }
                });
            saved = store.save(header, source, "capture-" + identity.token);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Blueprint capture failed", failure);
            notifyPlayer("qz_architect.capture.failed");
            return;
        } catch (LinkageError failure) {
            QzArchitect.LOG.error("Blueprint capture failed due to an incompatible block implementation", failure);
            notifyPlayer("qz_architect.capture.failed");
            return;
        }
        previewSession.confirm();
        clearSelection();
        notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
    }

    private void requestServerCapture(WorldClient world, CaptureRegion region, CaptureIdentity identity, String name) {
        long requestId = nextRequestId++;
        if (requestId <= 0) {
            nextRequestId = 2L;
            requestId = 1L;
        }
        final long submittedRequestId = requestId;
        pendingRequestId = requestId;
        pendingIdentity = identity;
        pendingWorld = world;
        pendingDimension = world.provider.dimensionId;
        try {
            pendingCapture = BlueprintCaptureNetwork.request(
                new BlueprintCaptureProtocol.Request(
                    requestId,
                    pendingDimension,
                    region.minX(),
                    region.minY(),
                    region.minZ(),
                    region.maxX(),
                    region.maxY(),
                    region.maxZ(),
                    QzArchitect.MODID + ":capture/" + identity.token,
                    name),
                new BlueprintCaptureNetwork.Completion() {

                    @Override
                    public void complete(long completedRequestId, Status status, byte[] qzbp, Throwable failure) {
                        onServerCaptureResult(completedRequestId, status, qzbp, failure);
                    }
                });
            notifyPlayer("qz_architect.capture.server_pending");
        } catch (RuntimeException failure) {
            clearPendingCapture(false);
            QzArchitect.LOG.error("Could not request server-authoritative blueprint capture "
                + submittedRequestId, failure);
            notifyPlayer("qz_architect.capture.server_failed");
        }
    }

    private void onServerCaptureResult(long requestId, Status status, byte[] qzbp, Throwable failure) {
        if (requestId != pendingRequestId) {
            return;
        }
        CaptureIdentity identity = pendingIdentity;
        WorldClient requestedWorld = pendingWorld;
        int requestedDimension = pendingDimension;
        clearPendingCapture(false);
        if (failure != null || status != Status.SUCCESS || qzbp == null) {
            if (failure != null) {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request " + requestId + " failed", failure);
            } else {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request {} returned {}",
                    Long.valueOf(requestId), status);
            }
            notifyPlayer("qz_architect.capture.server_failed");
            return;
        }
        CapturePreview preview = previewSession.getPreview();
        if (identity == null
            || requestedWorld == null
            || minecraft.theWorld != requestedWorld
            || requestedWorld.provider == null
            || requestedWorld.provider.dimensionId != requestedDimension
            || preview == null
            || !preview.belongsTo(requestedWorld, requestedDimension)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        try {
            Path saved = store.saveBytes(qzbp, "capture-" + identity.token);
            previewSession.confirm();
            clearSelection();
            notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
        } catch (IOException | RuntimeException failureToSave) {
            QzArchitect.LOG.error("Could not save server-authoritative blueprint capture", failureToSave);
            notifyPlayer("qz_architect.capture.failed");
        }
    }

    private void dispatchNamedCapture(
        WorldClient world,
        CaptureRegion region,
        int dimension,
        CaptureIdentity identity,
        String name) {
        CapturePreview preview = previewSession.getPreview();
        if (preview == null
            || world == null
            || minecraft.theWorld != world
            || world.provider == null
            || world.provider.dimensionId != dimension
            || !preview.belongsTo(world, dimension)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        if (minecraft.isSingleplayer()) {
            requestServerCapture(world, region, identity, name);
        } else {
            notifyPlayer("qz_architect.capture.client_fallback");
            captureLocally(world, region, identity, name);
        }
    }

    private MovingObjectPosition targetedBlock() {
        MovingObjectPosition hit = minecraft.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }
        return hit;
    }

    private static boolean allChunksLoaded(WorldClient world, CaptureRegion region) {
        if (world.getChunkProvider() == null || world.getChunkProvider().getClass() != ChunkProviderClient.class) {
            return false;
        }
        ChunkProviderClient provider = (ChunkProviderClient) world.getChunkProvider();
        for (long chunkX = region.minChunkX(); chunkX <= region.maxChunkX(); chunkX++) {
            for (long chunkZ = region.minChunkZ(); chunkZ <= region.maxChunkZ(); chunkZ++) {
                Chunk chunk = provider.provideChunk((int) chunkX, (int) chunkZ);
                if (chunk == null
                    || chunk.isEmpty()
                    || !chunk.isChunkLoaded
                    || !chunk.isAtLocation((int) chunkX, (int) chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private String relativeDisplayPath(Path saved) {
        Path gameDirectory = minecraft.mcDataDir.toPath().toAbsolutePath().normalize();
        Path normalized = saved.toAbsolutePath().normalize();
        if (normalized.startsWith(gameDirectory)) {
            return gameDirectory.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString();
    }

    private void notifyPlayer(String translationKey, Object... arguments) {
        try {
            if (minecraft.thePlayer != null) {
                minecraft.thePlayer.addChatComponentMessage(new ChatComponentTranslation(translationKey, arguments));
            }
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not show blueprint capture feedback: " + translationKey, failure);
        }
    }

    private void clearSelection() {
        clearPendingCapture(true);
        selectionWorld = null;
        previewSession.clear();
    }

    private void clearPendingCapture(boolean cancel) {
        CaptureCall call = pendingCapture;
        pendingCapture = null;
        pendingRequestId = 0L;
        pendingIdentity = null;
        pendingWorld = null;
        pendingDimension = 0;
        if (cancel && call != null) {
            call.cancel();
        }
    }

    private void cancelPreview() {
        clearSelection();
        notifyPlayer("qz_architect.capture.preview_cancelled");
    }

    private boolean hasKeyConflict() {
        int first = firstCornerKey.getKeyCode();
        int second = secondCornerKey.getKeyCode();
        int placement = placementKey.getKeyCode();
        return first != Keyboard.KEY_NONE && (first == second || first == placement)
            || second != Keyboard.KEY_NONE && second == placement;
    }

    private static final class CaptureIdentity {

        private final String token;
        private final String displayTime;

        private CaptureIdentity(String token, String displayTime) {
            this.token = token;
            this.displayTime = displayTime;
        }

        private static CaptureIdentity create() {
            Instant now = Instant.now();
            String uuid = UUID.randomUUID().toString().replace("-", "");
            return new CaptureIdentity(FILE_TIME.format(now) + '-' + uuid, DISPLAY_TIME.format(now));
        }
    }
}
