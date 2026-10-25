package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import club.heiqi.qz_architect.blueprint.model.BlueprintGroupNames;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 仅复用蓝图业务字段：显示名与目录名有不同的校验、根目录和提交语义。 */
final class FormBlueprintDialog {
    enum Kind { NAME, GROUP }
    final SceneEditState editor;
    final SceneNode node;
    private final Kind kind;
    private final ReadableSignal<Boolean> busy, permitted;
    private final Consumer<String> confirm;

    FormBlueprintDialog(ScenePageContext page, SceneAppearance style, ReadableSignal<SceneTheme> theme,
        Kind kind, ReadableSignal<Boolean> open, String initial, ReadableSignal<String> cancelText,
        ReadableSignal<String> context, ReadableSignal<List<String>> groups, ReadableSignal<Boolean> busy,
        ReadableSignal<Boolean> permitted, ReadableSignal<String> externalError, Consumer<String> confirm, Runnable cancel) {
        this.kind = kind;
        this.busy = busy;
        this.permitted = permitted;
        this.confirm = confirm;
        editor = new SceneEditState(page.domain(), initial);
        ReadableSignal<String> title = () -> BlueprintUi.tr(kind == Kind.NAME ? "qz_architect.name.title" : "qz_architect.group.title");
        ReadableSignal<String> error = page.domain().computed(page.scope(), () -> {
            if (!permitted.get() && !busy.get()) return BlueprintUi.tr("qz_architect.placement.browser.snapshot_changed");
            if (!valid()) return invalidMessage();
            String rejected = editor.snapshot().get().error;
            return externalError.get().isEmpty() ? rejected == null ? "" : rejected : externalError.get();
        });
        SceneNode input = SceneTextField.create(page, editor, theme, busy, this::submit,
            SceneTextField.SubmitPolicy.CONFIRM, () -> BlueprintUi.tr(kind == Kind.NAME
                ? "qz_architect.name.placeholder" : "qz_architect.group.placeholder"));
        SceneNode body = BlueprintUi.column(12).add(style.label(context, .9f, true));
        body.add(SceneField.create(page, theme, () -> new SceneField.Labels(
            BlueprintUi.tr(kind == Kind.NAME ? "qz_architect.name.placeholder" : "qz_architect.group.placeholder"),
            BlueprintUi.tr(kind == Kind.NAME ? "qz_architect.name.byte_counter" : "qz_architect.group.byte_counter",
                BlueprintNameRules.utf8Bytes(BlueprintNameRules.sanitize(editor.text().get())), BlueprintNameRules.MAX_UTF8_BYTES), error.get()),
            new SceneField.Content(style.field(input), input, null)));
        body.add(style.label(() -> kind == Kind.NAME
            ? BlueprintUi.tr("qz_architect.name.hint", BlueprintNameRules.MAX_UTF8_BYTES)
            : BlueprintUi.tr("qz_architect.group.hint"), .86f, true));
        if (kind == Kind.GROUP) {
            ReadableSignal<List<SceneSelect.Option<String>>> destinations = page.domain().computed(page.scope(), () -> {
                List<SceneSelect.Option<String>> options = new ArrayList<>();
                options.add(new SceneSelect.Option<>("", () -> BlueprintUi.tr("qz_architect.placement.browser.root")));
                for (String group : groups.get()) options.add(new SceneSelect.Option<>(group, () -> group));
                return Collections.unmodifiableList(options);
            });
            body.add(SceneSelect.create(page, destinations, editor.text(), editor::reset,
                () -> BlueprintUi.tr("qz_architect.group.existing", "", groups.get().size()), theme));
        }
        SceneCommand apply = SceneCommand.of(() -> !busy.get() && permitted.get() && valid(),
            () -> submit(editor.request(true)));
        SceneNode footer = SceneLayouts.wrap(8)
            .add(style.action(cancelText, null, cancel, SceneAppearance.Role.OUTLINE))
            .add(style.action(() -> BlueprintUi.tr(kind == Kind.NAME ? "qz_architect.name.confirm" : "qz_architect.group.confirm"),
                null, apply, SceneAppearance.Role.PRIMARY));
        node = SceneDialog.create(page, theme, open,
            () -> new SceneDialog.Options(title.get(), Math.round(theme.get().textStyle.logicalEm * 36),
                Math.round(theme.get().textStyle.logicalEm * 28)),
            new SceneDialog.Content(style.label(title, 1.3f, false),
                SceneScrollArea.create(page, body, SceneScrollArea.Options::new, theme).node(), footer, input, cancel));
    }

    void reset(String value) { editor.reset(value); }

    private boolean valid() {
        String raw = editor.text().get();
        return kind == Kind.NAME ? BlueprintNameRules.isValid(BlueprintNameRules.sanitize(raw))
            : raw.isEmpty() || BlueprintGroupNames.isValid(BlueprintGroupNames.sanitize(raw));
    }

    private String invalidMessage() {
        return kind == Kind.NAME ? BlueprintUi.tr("qz_architect.name.invalid", BlueprintNameRules.MAX_UTF8_BYTES)
            : BlueprintUi.tr("qz_architect.group.invalid");
    }

    private void submit(SceneEditState.Submission submission) {
        if (busy.get() || !permitted.get()) {
            editor.reject(submission, BlueprintUi.tr("qz_architect.placement.browser.snapshot_changed"));
            return;
        }
        String value;
        try {
            // 完全空串才表示根目录；纯空白必须交给目录名校验拒绝。
            value = kind == Kind.NAME ? BlueprintNameRules.validate(submission.text)
                : submission.text.isEmpty() ? null : BlueprintGroupNames.validate(submission.text);
        } catch (IllegalArgumentException invalid) {
            editor.reject(submission, invalidMessage());
            return;
        }
        // 业务回调的异常不能被误吞成字段校验失败。
        if (editor.accept(submission, value == null ? "" : value)) confirm.accept(value);
    }
}
