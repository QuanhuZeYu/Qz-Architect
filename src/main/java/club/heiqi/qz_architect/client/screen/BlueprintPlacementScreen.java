package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
import club.heiqi.uilib.ui.scene.control.SceneToggle;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.resources.I18n;

/** Transparent modal placement console anchored to the right edge of the world view. */
public final class BlueprintPlacementScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final PlacementSurface surface;

    public BlueprintPlacementScreen(ClientBlueprintPlacementController controller) {
        this(controller, new PlacementSurface(controller.getSession()));
    }

    private BlueprintPlacementScreen(
        ClientBlueprintPlacementController controller,
        PlacementSurface surface) {
        super(null, surface);
        this.controller = Objects.requireNonNull(controller, "controller");
        this.surface = surface;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        UiAction action = surface.consumeAction();
        if (action == null) {
            return;
        }
        switch (action.type) {
            case UiAction.MOVE:
                controller.movePlayerSpace(action.first, action.second, action.third);
                return;
            case UiAction.YAW:
                controller.adjustYaw(action.first);
                return;
            case UiAction.PITCH:
                controller.adjustPitch(action.first);
                return;
            case UiAction.FORCE:
                controller.setForce(action.force);
                return;
            case UiAction.SKIP:
                controller.setSkipUnplaceable(action.force);
                return;
            case UiAction.TRANSFORM:
                controller.applyTransform(transformOperation(action.first));
                return;
            case UiAction.RESET_TRANSFORM:
                controller.resetTransform();
                return;
            case UiAction.SUBMIT:
                controller.submitPlacement();
                return;
            case UiAction.CANCEL:
                controller.cancelPlacement();
                return;
            default:
                throw new AssertionError(action.type);
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        ClientPlacementSession session = controller.getSession();
        if (keyCode == Keyboard.KEY_ESCAPE && session != null && session.isSubmitting()) {
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void onGuiClosed() {
        try {
            super.onGuiClosed();
        } finally {
            controller.onPlacementScreenClosed(this);
        }
    }

    @Override
    public void drawDefaultBackground() {}

    public void refresh(String statusKey) {
        surface.refresh(controller.getSession(), statusKey);
    }

    private static final class PlacementSurface extends AbstractSceneHostWidget {

        private static final int PANEL_BG = 0xED0A1116;
        private static final int PANEL_BORDER = 0xFF385563;
        private static final int ACCENT = 0xFF72D9C8;
        private static final int WARNING = 0xFFFFC857;
        private static final int TITLE = 0xFFF3F7F6;
        private static final int MUTED = 0xFF9BB0B7;
        private static final int READOUT_BG = 0xCC172128;

        private final SceneNode root;
        private final Signal<String> fileSignal;
        private final Signal<String> boundsSignal;
        private final Signal<String> sizeSignal;
        private final Signal<String> cameraSignal;
        private final Signal<String> statusSignal;
        private final Signal<Boolean> forceSignal;
        private final Signal<Boolean> skipSignal;
        private final Signal<Boolean> editableSignal;
        private final Signal<UiAction> actionSignal = Signal.create(null);

        private PlacementSurface(ClientPlacementSession session) {
            super(new LwjglInputSource(new LwjglStateReader()));
            if (session == null) {
                throw new IllegalStateException("Placement screen requires an active session");
            }

            fileSignal = Signal.create("");
            boundsSignal = Signal.create("");
            sizeSignal = Signal.create("");
            cameraSignal = Signal.create("");
            statusSignal = Signal.create("");
            forceSignal = Signal.create(Boolean.FALSE);
            skipSignal = Signal.create(Boolean.FALSE);
            editableSignal = Signal.create(Boolean.TRUE);

            root = SceneNode.row();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setMainAxisAlign(MainAxisAlign.END);
            root.setCrossAxisAlign(CrossAxisAlign.STRETCH);
            root.setPadding(18);
            root.setHitTestable(false);

            SceneNode panel = SceneNode.column(10);
            panel.setPreferredWidth(388);
            panel.setMaxWidth(420);
            panel.setFillParentHeight(true);
            panel.setPadding(16);
            panel.setBorderWidth(1);
            panel.setBorderColor(PANEL_BORDER);
            panel.setCornerRadius(5);
            panel.setBackgroundColor(PANEL_BG);
            panel.setHitTestable(false);
            root.appendChild(panel);

            SceneNode accent = new SceneNode();
            accent.setPreferredHeight(3);
            accent.setBackgroundColor(ACCENT);
            accent.setHitTestable(false);
            panel.appendChild(accent);
            panel.appendChild(text(I18n.format("qz_architect.placement.title"), TITLE, 23, 30));
            panel.appendChild(boundText(fileSignal, ACCENT, 14, 24));
            panel.appendChild(rule(PANEL_BORDER));

            SceneScrollContainer.attach(runtime, panel, 2, 10, 0x00000000, 0, content -> {
                content.appendChild(section("qz_architect.placement.section.position"));
                content.appendChild(readout(boundsSignal));
                content.appendChild(boundText(sizeSignal, MUTED, 13, 22));
                content.appendChild(text(I18n.format("qz_architect.placement.ghost.legend"), MUTED, 11, 38));
                content.appendChild(movementButtons());
                content.appendChild(rule(0xFF263A43));
                content.appendChild(section("qz_architect.placement.section.transform"));
                content.appendChild(transformButtons());
                content.appendChild(rule(0xFF263A43));
                content.appendChild(section("qz_architect.placement.section.camera"));
                content.appendChild(readout(cameraSignal));
                content.appendChild(cameraButtons());
                content.appendChild(rule(0xFF263A43));
                content.appendChild(section("qz_architect.placement.section.policy"));
                mountForceToggle(content);
                mountSkipToggle(content);
                content.appendChild(text(
                    I18n.format("qz_architect.placement.force_warning"), WARNING, 12, 34));
                content.appendChild(statusCard());
            });

            panel.appendChild(rule(PANEL_BORDER));
            panel.appendChild(actionButtons());
            refresh(session, "qz_architect.placement.status.ready");
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        private SceneNode movementButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(112);
            SceneNode horizontal = controlRow();
            mountButton(horizontal, "qz_architect.placement.direction.left", editableSignal,
                new UiAction(UiAction.MOVE, -1, 0, 0), false, 0);
            mountButton(horizontal, "qz_architect.placement.direction.right", editableSignal,
                new UiAction(UiAction.MOVE, 1, 0, 0), false, 0);
            column.appendChild(horizontal);
            SceneNode vertical = controlRow();
            mountButton(vertical, "qz_architect.placement.direction.down", editableSignal,
                new UiAction(UiAction.MOVE, 0, -1, 0), false, 0);
            mountButton(vertical, "qz_architect.placement.direction.up", editableSignal,
                new UiAction(UiAction.MOVE, 0, 1, 0), false, 0);
            column.appendChild(vertical);
            SceneNode depth = controlRow();
            mountButton(depth, "qz_architect.placement.direction.backward", editableSignal,
                new UiAction(UiAction.MOVE, 0, 0, -1), false, 0);
            mountButton(depth, "qz_architect.placement.direction.forward", editableSignal,
                new UiAction(UiAction.MOVE, 0, 0, 1), false, 0);
            column.appendChild(depth);
            return column;
        }

        private SceneNode cameraButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(73);
            SceneNode yaw = controlRow();
            mountButton(yaw, "qz_architect.placement.camera.yaw_negative", editableSignal,
                new UiAction(UiAction.YAW, -5, 0, 0), false, 0);
            mountButton(yaw, "qz_architect.placement.camera.yaw_positive", editableSignal,
                new UiAction(UiAction.YAW, 5, 0, 0), false, 0);
            column.appendChild(yaw);
            SceneNode pitch = controlRow();
            mountButton(pitch, "qz_architect.placement.camera.pitch_negative", editableSignal,
                new UiAction(UiAction.PITCH, -5, 0, 0), false, 0);
            mountButton(pitch, "qz_architect.placement.camera.pitch_positive", editableSignal,
                new UiAction(UiAction.PITCH, 5, 0, 0), false, 0);
            column.appendChild(pitch);
            return column;
        }

        private SceneNode transformButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(112);
            SceneNode rotations = controlRow();
            mountButton(rotations, "qz_architect.placement.transform.rotate_x", editableSignal,
                new UiAction(UiAction.TRANSFORM, 0, 0, 0), false, 104);
            mountButton(rotations, "qz_architect.placement.transform.rotate_y", editableSignal,
                new UiAction(UiAction.TRANSFORM, 1, 0, 0), false, 104);
            mountButton(rotations, "qz_architect.placement.transform.rotate_z", editableSignal,
                new UiAction(UiAction.TRANSFORM, 2, 0, 0), false, 104);
            column.appendChild(rotations);
            SceneNode mirrors = controlRow();
            mountButton(mirrors, "qz_architect.placement.transform.mirror_x", editableSignal,
                new UiAction(UiAction.TRANSFORM, 3, 0, 0), false, 104);
            mountButton(mirrors, "qz_architect.placement.transform.mirror_y", editableSignal,
                new UiAction(UiAction.TRANSFORM, 4, 0, 0), false, 104);
            mountButton(mirrors, "qz_architect.placement.transform.mirror_z", editableSignal,
                new UiAction(UiAction.TRANSFORM, 5, 0, 0), false, 104);
            column.appendChild(mirrors);
            SceneNode reset = controlRow();
            mountButton(reset, "qz_architect.placement.transform.reset", editableSignal,
                new UiAction(UiAction.RESET_TRANSFORM, 0, 0, 0), false, 324);
            column.appendChild(reset);
            return column;
        }

        private static SceneNode controlRow() {
            SceneNode row = SceneNode.row(6);
            row.setPreferredHeight(34);
            return row;
        }

        private void mountForceToggle(SceneNode parent) {
            MountHandle handle = runtime.mount(parent, SceneToggle.create(runtime, new SceneToggle.Props(
                forceSignal,
                Signal.create(I18n.format("qz_architect.placement.force")),
                editableSignal,
                next -> actionSignal.set(UiAction.force(Boolean.TRUE.equals(next))))));
            handle.getRoot().setPreferredHeight(30);
        }

        private void mountSkipToggle(SceneNode parent) {
            MountHandle handle = runtime.mount(parent, SceneToggle.create(runtime, new SceneToggle.Props(
                skipSignal,
                Signal.create(I18n.format("qz_architect.placement.skip_unplaceable")),
                editableSignal,
                next -> actionSignal.set(UiAction.skip(Boolean.TRUE.equals(next))))));
            handle.getRoot().setPreferredHeight(30);
        }

        private SceneNode actionButtons() {
            SceneNode row = SceneNode.row(8);
            row.setPreferredHeight(38);
            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            row.appendChild(spacer);
            mountButton(row, "qz_architect.placement.cancel", editableSignal,
                new UiAction(UiAction.CANCEL, 0, 0, 0), false, 100);
            mountButton(row, "qz_architect.placement.submit", editableSignal,
                new UiAction(UiAction.SUBMIT, 0, 0, 0), true, 110);
            return row;
        }

        private SceneNode statusCard() {
            SceneNode card = SceneNode.column(4);
            card.setPreferredHeight(58);
            card.setPadding(9);
            card.setBorderWidth(1);
            card.setBorderColor(ACCENT);
            card.setCornerRadius(4);
            card.setBackgroundColor(READOUT_BG);
            card.setHitTestable(false);
            card.appendChild(text(I18n.format("qz_architect.placement.section.status"), MUTED, 11, 16));
            card.appendChild(boundText(statusSignal, TITLE, 13, 24));
            return card;
        }

        private SceneNode readout(Signal<String> value) {
            SceneNode card = SceneNode.column();
            card.setPreferredHeight(38);
            card.setPadding(8);
            card.setBorderWidth(1);
            card.setBorderColor(0xFF263A43);
            card.setCornerRadius(3);
            card.setBackgroundColor(READOUT_BG);
            card.setHitTestable(false);
            card.appendChild(boundText(value, TITLE, 14, 22));
            return card;
        }

        private SceneNode section(String translationKey) {
            return text(I18n.format(translationKey), ACCENT, 12, 20);
        }

        private SceneNode boundText(Signal<String> value, int color, int fontSize, int height) {
            SceneNode node = text("", color, fontSize, height);
            runtime.bind(value, node::setText);
            return node;
        }

        private void mountButton(
            SceneNode parent,
            String translationKey,
            Signal<Boolean> enabled,
            final UiAction action,
            boolean primary,
            int width) {
            MountHandle handle = runtime.mount(parent, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(I18n.format(translationKey)),
                enabled,
                () -> actionSignal.set(action),
                primary ? SceneButtonVariant.PRIMARY : SceneButtonVariant.STANDARD)));
            if (width > 0) {
                handle.getRoot().setPreferredWidth(width);
            } else {
                handle.getRoot().setPercentWidth(47);
            }
            handle.getRoot().setPreferredHeight(34);
        }

        private UiAction consumeAction() {
            UiAction action = actionSignal.get();
            if (action != null) {
                actionSignal.set(null);
                runtime.flush();
            }
            return action;
        }

        private void refresh(ClientPlacementSession session, String statusKey) {
            if (session == null) {
                return;
            }
            PlacementBounds bounds = session.getBounds();
            BlueprintHeader header = session.getBlueprint().getHeader();
            fileSignal.set(abbreviate(session.getFileName(), 44));
            boundsSignal.set(I18n.format(
                "qz_architect.placement.readout.origin",
                Integer.valueOf(bounds.minX()),
                Integer.valueOf(bounds.minY()),
                Integer.valueOf(bounds.minZ())));
            sizeSignal.set(I18n.format(
                "qz_architect.placement.readout.size",
                Long.valueOf(header.getSizeX()),
                Long.valueOf(header.getSizeY()),
                Long.valueOf(header.getSizeZ())));
            cameraSignal.set(I18n.format(
                "qz_architect.placement.readout.camera",
                Float.valueOf(session.getYawOffset()),
                Float.valueOf(session.getPitchOffset())));
            statusSignal.set(I18n.format(statusKey));
            forceSignal.set(Boolean.valueOf(session.isForce()));
            skipSignal.set(Boolean.valueOf(session.isSkipUnplaceable()));
            editableSignal.set(Boolean.valueOf(!session.isSubmitting()));
            runtime.flush();
        }

        private static SceneNode text(String value, int color, int fontSize, int height) {
            SceneNode node = new SceneNode();
            node.setText(value);
            node.setTextColor(color);
            node.setFontSize(fontSize);
            node.setPreferredHeight(height);
            node.setHitTestable(false);
            return node;
        }

        private static SceneNode rule(int color) {
            SceneNode node = new SceneNode();
            node.setPreferredHeight(1);
            node.setBackgroundColor(color);
            node.setHitTestable(false);
            return node;
        }

        private static String abbreviate(String value, int maxCodePoints) {
            if (value.codePointCount(0, value.length()) <= maxCodePoints) {
                return value;
            }
            int end = value.offsetByCodePoints(0, maxCodePoints - 3);
            return value.substring(0, end) + "...";
        }
    }

    private static OrthogonalTransform transformOperation(int code) {
        switch (code) {
            case 0: return OrthogonalTransform.quarterTurnX();
            case 1: return OrthogonalTransform.quarterTurnY();
            case 2: return OrthogonalTransform.quarterTurnZ();
            case 3: return OrthogonalTransform.mirrorX();
            case 4: return OrthogonalTransform.mirrorY();
            case 5: return OrthogonalTransform.mirrorZ();
            default: throw new IllegalArgumentException("Unknown placement transform operation: " + code);
        }
    }

    private static final class UiAction {

        private static final int MOVE = 1;
        private static final int YAW = 2;
        private static final int PITCH = 3;
        private static final int FORCE = 4;
        private static final int SUBMIT = 5;
        private static final int CANCEL = 6;
        private static final int TRANSFORM = 7;
        private static final int RESET_TRANSFORM = 8;
        private static final int SKIP = 9;

        private final int type;
        private final int first;
        private final int second;
        private final int third;
        private final boolean force;

        private UiAction(int type, int first, int second, int third) {
            this(type, first, second, third, false);
        }

        private UiAction(int type, int first, int second, int third, boolean force) {
            this.type = type;
            this.first = first;
            this.second = second;
            this.third = third;
            this.force = force;
        }

        private static UiAction force(boolean force) {
            return new UiAction(FORCE, 0, 0, 0, force);
        }

        private static UiAction skip(boolean enabled) {
            return new UiAction(SKIP, 0, 0, 0, enabled);
        }
    }
}
