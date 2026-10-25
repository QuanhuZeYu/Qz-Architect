package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.capture.CaptureDraft;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 持有面板编辑文本；有效范围与名称实时交给控制器，世界草稿仍是唯一权威。 */
final class CaptureDraftPage implements ScenePage {
    private static final String PREFIX = "qz_architect.capture_draft.";
    private static final String[] COORDINATES = {"min_x", "min_y", "min_z", "max_x", "max_y", "max_z"};
    private final ClientBlueprintCaptureController controller;
    private final CaptureDraft draft;
    private final SceneEditState[] coordinates = new SceneEditState[COORDINATES.length];
    private SceneEditState name;
    private Signal<CaptureRegion> acceptedRegion;
    private String acceptedName;
    private Runnable close;
    private boolean closed, updating;

    CaptureDraftPage(ClientBlueprintCaptureController controller, CaptureDraft draft) {
        this.controller = controller;
        this.draft = draft;
    }

    void closeWith(Runnable close) { this.close = close; }

    @Override
    public void build(ScenePageContext page) {
        closed = false;
        page.own(() -> closed = true);
        SceneAppearance style = BlueprintUi.appearance(page);
        ReadableSignal<SceneTheme> theme = () -> style.colors.get().source;
        CaptureRegion region = draft.getRegion();
        acceptedRegion = page.domain().signal(region);
        acceptedName = draft.getName();
        name = new SceneEditState(page.domain(), acceptedName);
        int[] values = {region.minX(), region.minY(), region.minZ(), region.maxX(), region.maxY(), region.maxZ()};
        for (int index = 0; index < coordinates.length; index++) {
            coordinates[index] = new SceneEditState(page.domain(), Integer.toString(values[index]));
        }
        ReadableSignal<String> regionError = page.domain().computed(page.scope(), this::regionError);
        ReadableSignal<String> nameError = page.domain().computed(page.scope(), () -> validName() ? ""
            : BlueprintUi.tr("qz_architect.name.invalid", BlueprintNameRules.MAX_UTF8_BYTES));
        SceneNode nameInput = SceneTextField.create(page, name, theme, () -> closed,
            this::updateName, SceneTextField.SubmitPolicy.INPUT, () -> BlueprintUi.tr("qz_architect.name.placeholder"));
        SceneNode body = BlueprintUi.column(10)
            .add(style.label(() -> BlueprintUi.tr(PREFIX + "hint"), .9f, true))
            .add(SceneField.create(page, theme,
                () -> new SceneField.Labels(BlueprintUi.tr("qz_architect.name.placeholder"),
                    BlueprintUi.tr("qz_architect.name.hint", BlueprintNameRules.MAX_UTF8_BYTES), nameError.get()),
                new SceneField.Content(style.field(nameInput), nameInput, null)));
        // 每轴的两端并列，窄视口由通用 wrap 与滚动区域处理。
        for (int axis = 0; axis < 3; axis++) {
            SceneNode row = SceneLayouts.wrap(8);
            for (int end = 0; end < 2; end++) {
                int index = axis + end * 3;
                SceneEditState editor = coordinates[index];
                SceneNode input = SceneTextField.create(page, editor, theme, () -> closed,
                    submission -> updateRegion(editor, submission), SceneTextField.SubmitPolicy.INPUT);
                row.add(SceneField.create(page, theme,
                    () -> new SceneField.Labels(BlueprintUi.tr(PREFIX + COORDINATES[index]), "", ""),
                    new SceneField.Content(style.field(input), input, null)));
            }
            body.add(row);
        }
        body.add(style.label(regionError, .9f, true));
        body.add(style.label(() -> {
            CaptureRegion current = acceptedRegion.get();
            return BlueprintUi.tr(PREFIX + "size", current.sizeX(), current.sizeY(), current.sizeZ());
        }, 1f, true));
        SceneCommand capture = SceneCommand.of(() -> !closed && regionError.get().isEmpty()
            && nameError.get().isEmpty() && !composing(), this::capture);
        SceneNode footer = SceneLayouts.wrap(8)
            .add(style.action(() -> BlueprintUi.tr(PREFIX + "close"), null, this::leave, SceneAppearance.Role.OUTLINE))
            .add(style.action(() -> BlueprintUi.tr(PREFIX + "discard"), null,
                SceneCommand.of(() -> !closed, this::discard), SceneAppearance.Role.OUTLINE))
            .add(style.action(() -> BlueprintUi.tr(PREFIX + "capture"), null, capture, SceneAppearance.Role.PRIMARY));
        ReadableSignal<String> title = () -> BlueprintUi.tr(PREFIX + "title");
        page.mountOwned(SceneDialog.create(page, theme, () -> true,
            () -> new SceneDialog.Options(title.get(), Math.round(theme.get().textStyle.logicalEm * 40),
                Math.round(theme.get().textStyle.logicalEm * 38)),
            new SceneDialog.Content(style.label(title, 1.3f, false),
                SceneScrollArea.create(page, body, SceneScrollArea.Options::new, theme).node(),
                footer, nameInput, this::leave)));
    }

    void observe() {
        if (!closed && !controller.isCurrentDraft(draft)) leave();
    }

    private boolean current() {
        if (closed) return false;
        if (controller.isCurrentDraft(draft)) return true;
        leave();
        return false;
    }

    private boolean validName() {
        return BlueprintNameRules.isValid(BlueprintNameRules.sanitize(name.text().get()));
    }

    private int[] coordinateValues() {
        int[] values = new int[coordinates.length];
        for (int index = 0; index < values.length; index++) {
            values[index] = Integer.parseInt(coordinates[index].text().get().trim());
        }
        return values;
    }

    private String regionError() {
        int[] values;
        try { values = coordinateValues(); }
        catch (NumberFormatException invalid) { return BlueprintUi.tr(PREFIX + "integer_required"); }
        return ordered(values) ? "" : BlueprintUi.tr(PREFIX + "range_reversed");
    }

    private static boolean ordered(int[] values) {
        return values[0] <= values[3] && values[1] <= values[4] && values[2] <= values[5];
    }

    private void updateRegion(SceneEditState editor, SceneEditState.Submission submission) {
        if (updating || !current()) return;
        // accept 和控制器通知都可能同步结算响应式订阅，整个发布过程只受理一次输入。
        updating = true;
        try {
            String error = regionError();
            if (!error.isEmpty()) { editor.reject(submission, error); return; }
            int[] values = coordinateValues();
            // between 会自动排序，因此必须在明确检查各轴 min <= max 后才调用。
            CaptureRegion region = CaptureRegion.between(values[0], values[1], values[2], values[3], values[4], values[5]);
            if (editor.accept(submission, submission.text)) {
                controller.updateDraft(draft, region, acceptedName);
                if (!closed) acceptedRegion.set(region);
            }
        } finally { updating = false; }
    }

    private void updateName(SceneEditState.Submission submission) {
        if (updating || !current()) return;
        updating = true;
        try {
            String value;
            try { value = BlueprintNameRules.validate(submission.text); }
            catch (IllegalArgumentException invalid) {
                name.reject(submission, BlueprintUi.tr("qz_architect.name.invalid", BlueprintNameRules.MAX_UTF8_BYTES));
                return;
            }
            // 输入期保留尾随空格供继续输入，权威名称仍使用规范化值。
            if (name.accept(submission, submission.complete ? value : submission.text)) {
                controller.updateDraft(draft, acceptedRegion.get(), value);
                acceptedName = value;
            }
        } finally { updating = false; }
    }

    private boolean composing() {
        if (name.snapshot().get().composing) return true;
        for (SceneEditState editor : coordinates) if (editor.snapshot().get().composing) return true;
        return false;
    }

    private void capture() {
        if (updating || !current() || !regionError().isEmpty() || !validName() || composing()) return;
        String value = BlueprintNameRules.validate(name.text().get());
        updating = true;
        try { controller.updateDraft(draft, acceptedRegion.get(), value); }
        finally { updating = false; }
        if (!current()) return;
        leave();
        controller.startDraftCapture(draft);
    }

    private void discard() {
        if (updating || !current()) return;
        leave();
        controller.discardDraft(draft);
    }

    private void leave() {
        if (closed) return;
        closed = true;
        close.run();
    }
}
