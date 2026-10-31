package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.BindingActivation;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;

/** 虚拟行承载有限卡片；真实几何只发布列数意图，量排与绘制仍由 UILib 维护。 */
final class MaterialGridView<T, K> {

    private final ScenePageContext page;
    private final ReadableSignal<List<T>> items;
    private final Function<T, K> key;
    private final Owner owner;
    private final Signal<Integer> columns;
    private final Map<Target<K>, SceneNode> targets = new HashMap<>();
    private SceneVirtualList<Group<T>, Integer> list;
    private Focus<K> pending, remembered;
    private SceneGeometryView lastGeometry;

    MaterialGridView(ScenePageContext page, ReadableSignal<List<T>> items, Function<T, K> key) {
        this.page = page;
        this.items = items;
        this.key = key;
        owner = page.scope()
            .child();
        columns = page.domain()
            .signal(1);
    }

    SceneNode create(Function<ReadableSignal<T>, SceneNode> card) {
        ReadableSignal<List<Group<T>>> groups = page.domain()
            .computed(owner, () -> groups(items.get(), columns.get()));
        list = SceneVirtualList.create(page, groups, row -> row.index, row -> {
            SceneNode line = PanelStyle.row(0)
                .bind(NodeBinding.value(() -> gap(), SceneNode::gap));
            line.bind(
                NodeBinding.repeat(
                    () -> row.get().cells,
                    cell -> cell.key,
                    cell -> cell.get().item == null ? PanelStyle.column()
                        .size(Size.fill(1), Size.fixed(1)) : card.apply(() -> cell.get().item)));
            return line.bind(NodeBinding.value(() -> gap(), SceneNode::padding));
        },
            () -> new SceneVirtualList.Options().estimatedRowHeight(PanelStyle.em(page) * 14)
                .overscan(PanelStyle.em(page) * 3));
        list.node()
            .bind((runtime, self, scope) -> {
                page.domain()
                    .effect(scope, () -> {
                        SceneNode focused = runtime.focusRouter()
                            .focused()
                            .get();
                        if (focused != null) remembered = capture(runtime, lastGeometry);
                    });
                scope.own(runtime.observeGeometry(self, geometry -> {
                    // 挂载首轮尚无已发布几何，等待正式量排结果再派生列数。
                    if (geometry == null) return;
                    lastGeometry = geometry;
                    // 同列数的数据增删也会让材料跨行；仅恢复因旧节点释放而丢失的焦点。
                    if (pending == null && remembered != null
                        && remembered.old.runtime() != runtime
                        && runtime.focusRouter()
                            .focused()
                            .get() == null) {
                        pending = remembered;
                        reveal(pending.target.key);
                    }
                    club.heiqi.uilib.ui.scene.layout.SceneGeometryView.Entry entry = geometry.asControl(self)
                        .get(self);
                    if (entry == null) return;
                    int width = Math.max(1, entry.box.width - 2 * self.padding() - gap() * 2);
                    int count = Math.max(1, (int) (((long) width + gap()) / (PanelStyle.em(page) * 18L + gap())));
                    if (count != columns.get()) {
                        remember(runtime, geometry);
                        columns.set(count);
                        if (pending != null) reveal(pending.target.key);
                    } else restore(runtime, geometry);
                }));
                return new BindingActivation() {

                    public void refresh() {}

                    public void close() {
                        pending = null;
                        remembered = null;
                        lastGeometry = null;
                        targets.clear();
                    }
                };
            });
        return PanelStyle.full(PanelStyle.row(0))
            .add(list.node())
            .add(SceneScrollbar.create(page, list.node()))
            .own(owner);
    }

    SceneNode track(K item, String role, SceneNode node) {
        Target<K> target = new Target<>(item, role);
        targets.put(target, node);
        return node.own(() -> targets.remove(target, node));
    }

    void focus(K item) {
        SceneNode old = page.runtime()
            .focusRouter()
            .focused()
            .get();
        BooleanSupplier current = page.runtime()
            .focusRouter()
            .captureRange()::current;
        pending = new Focus<>(new Target<>(item, "detail"), old, null, current);
        reveal(item);
    }

    private int gap() {
        return Math.max(6, PanelStyle.em(page) / 2);
    }

    private List<Group<T>> groups(List<T> values, int count) {
        List<Group<T>> result = new ArrayList<>();
        for (int start = 0; start < values.size(); start += count) {
            List<Cell<T>> cells = new ArrayList<>();
            for (int column = 0; column < count; column++) {
                T item = start + column < values.size() ? values.get(start + column) : null;
                cells.add(new Cell<>(item, item == null ? new Empty(column) : key.apply(item)));
            }
            result.add(new Group<>(start / count, cells));
        }
        return result;
    }

    private void remember(SceneRuntime runtime, SceneGeometryView geometry) {
        Focus<K> focus = capture(runtime, geometry);
        if (focus != null) pending = focus;
    }

    private Focus<K> capture(SceneRuntime runtime, SceneGeometryView geometry) {
        SceneNode focused = runtime.focusRouter()
            .focused()
            .get();
        for (Map.Entry<Target<K>, SceneNode> entry : targets.entrySet())
            if (entry.getValue() == focused) return new Focus<>(
                entry.getKey(),
                focused,
                geometry,
                runtime.focusRouter()
                    .captureRange()::current);
        return null;
    }

    private boolean reveal(K item) {
        List<T> values = items.get();
        for (int i = 0; i < values.size(); i++) if (key.apply(values.get(i))
            .equals(item)) return list.reveal(i / columns.get());
        pending = null;
        return false;
    }

    private void restore(SceneRuntime runtime, SceneGeometryView geometry) {
        Focus<K> intent = pending;
        if (intent == null || geometry == intent.before) return;
        SceneNode focused = runtime.focusRouter()
            .focused()
            .get();
        if (!intent.current.getAsBoolean() || focused != null && focused != intent.old) {
            pending = null;
            return;
        }
        SceneNode target = targets.get(intent.target);
        if (target == null || target.runtime() != runtime || geometry.get(target) == null) {
            reveal(intent.target.key);
            return;
        }
        pending = null;
        if (runtime.focusRouter()
            .request(runtime.captureMount(target))) runtime.requestInputReveal(target);
    }

    private static final class Group<T> {

        final int index;
        final List<Cell<T>> cells;

        Group(int index, List<Cell<T>> cells) {
            this.index = index;
            this.cells = cells;
        }
    }

    private static final class Cell<T> {

        final T item;
        final Object key;

        Cell(T item, Object key) {
            this.item = item;
            this.key = key;
        }
    }

    private static final class Empty {

        final int index;

        Empty(int index) {
            this.index = index;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Empty && index == ((Empty) other).index;
        }

        @Override
        public int hashCode() {
            return index;
        }
    }

    private static final class Target<K> {

        final K key;
        final String role;

        Target(K key, String role) {
            this.key = key;
            this.role = role;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Target)) return false;
            Target<?> target = (Target<?>) other;
            return key.equals(target.key) && role.equals(target.role);
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, role);
        }
    }

    private static final class Focus<K> {

        final Target<K> target;
        final SceneNode old;
        final SceneGeometryView before;
        final BooleanSupplier current;

        Focus(Target<K> target, SceneNode old, SceneGeometryView before, BooleanSupplier current) {
            this.target = target;
            this.old = old;
            this.before = before;
            this.current = current;
        }
    }
}
