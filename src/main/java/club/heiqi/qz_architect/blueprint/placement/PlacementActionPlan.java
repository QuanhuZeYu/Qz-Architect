package club.heiqi.qz_architect.blueprint.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 当前段的只读动作快照；只保存本段已登记的动作与写入成员的核对绑定，不保存全域空槽，也不持久化。 */
public final class PlacementActionPlan {
    public enum ActionKind { SKIP_AIR, SKIP_MATCHED, SKIP_OCCUPIED, PLACE, REMOVE_THEN_PLACE, REMOVE_MATCHED }

    public static final class Action {
        private final ActionKind kind;
        private final long anchorIndex;
        private final List<Long> memberIndices;
        private Action(ActionKind kind, long anchorIndex, List<Long> memberIndices) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.anchorIndex = anchorIndex;
            this.memberIndices = Collections.unmodifiableList(new ArrayList<Long>(memberIndices));
        }
        public ActionKind kind() { return kind; }
        public long anchorIndex() { return anchorIndex; }
        public List<Long> memberIndices() { return memberIndices; }
    }

    /** 写入成员冻结的核对目标：世界格与有效放置目标；REMOVE_MATCHED 只要求格为空，目标为 null。 */
    public static final class Binding {
        private final ObservedWorldCell cell;
        private final EffectivePlacementTarget target;
        private Binding(ObservedWorldCell cell, EffectivePlacementTarget target) {
            this.cell = Objects.requireNonNull(cell, "cell");
            this.target = target;
        }
        public ObservedWorldCell cell() { return cell; }
        public EffectivePlacementTarget target() { return target; }
    }

    public static Builder builder(long volume) {
        if (volume < 0L) throw new IllegalArgumentException("Invalid placement action volume: " + volume);
        return new Builder(volume);
    }

    public static final class Builder {
        private final long volume;
        private final Map<Long, Action> actions = new LinkedHashMap<Long, Action>();
        private final Map<Long, Binding> bindings = new LinkedHashMap<Long, Binding>();
        private boolean frozen;
        private Builder(long volume) { this.volume = volume; }
        public Builder put(long index, ActionKind kind) {
            checkMutable(); requireIndex(index); requireFree(index);
            List<Long> members = new ArrayList<Long>(1); members.add(Long.valueOf(index));
            actions.put(Long.valueOf(index), new Action(kind, index, members));
            return this;
        }
        public Builder putAtomic(long anchorIndex, long partnerIndex, ActionKind kind) {
            checkMutable(); requireIndex(anchorIndex); requireIndex(partnerIndex);
            if (anchorIndex == partnerIndex) throw new IllegalArgumentException("Atomic action requires distinct members");
            requireFree(anchorIndex); requireFree(partnerIndex);
            List<Long> members = new ArrayList<Long>(2);
            members.add(Long.valueOf(anchorIndex)); members.add(Long.valueOf(partnerIndex));
            Action action = new Action(kind, anchorIndex, members);
            actions.put(Long.valueOf(anchorIndex), action); actions.put(Long.valueOf(partnerIndex), action);
            return this;
        }
        /**
         * 为已登记的写入成员冻结核对目标；跳过类动作没有写入，不可绑定。
         *
         * @throws IllegalStateException 成员未登记或已绑定
         * @throws IllegalArgumentException 跳过类动作，或目标与动作不符（放置类必须带目标，REMOVE_MATCHED 不带）
         */
        public Builder bind(long index, ObservedWorldCell cell, EffectivePlacementTarget target) {
            checkMutable(); requireIndex(index);
            Objects.requireNonNull(cell, "cell");
            Action action = actions.get(Long.valueOf(index));
            if (action == null) throw new IllegalStateException("Placement action not registered: " + index);
            if (PlacementVerification.isSkip(action.kind())) {
                throw new IllegalArgumentException("Skipped member has nothing to verify: " + index);
            }
            if ((action.kind() == ActionKind.REMOVE_MATCHED) != (target == null)) {
                throw new IllegalArgumentException("Target does not fit " + action.kind() + " at " + index);
            }
            if (bindings.containsKey(Long.valueOf(index))) {
                throw new IllegalStateException("Placement member already bound: " + index);
            }
            bindings.put(Long.valueOf(index), new Binding(cell, target));
            return this;
        }
        public boolean isRegistered(long index) { requireIndex(index); return actions.containsKey(Long.valueOf(index)); }
        public PlacementActionPlan freeze() {
            checkMutable(); frozen = true; return new PlacementActionPlan(volume, actions, bindings);
        }
        private void checkMutable() { if (frozen) throw new IllegalStateException("Placement action plan builder is frozen"); }
        private void requireIndex(long index) { if (index < 0L || index >= volume) throw new IndexOutOfBoundsException("Placement action index: " + index); }
        private void requireFree(long index) { if (actions.containsKey(Long.valueOf(index))) throw new IllegalStateException("Placement action already registered: " + index); }
    }

    private final long volume;
    private final Map<Long, Action> byIndex;
    private final List<Action> actions;
    private final Map<Long, Binding> bindings;
    private PlacementActionPlan(long volume, Map<Long, Action> source, Map<Long, Binding> boundTargets) {
        this.volume = volume;
        byIndex = Collections.unmodifiableMap(new LinkedHashMap<Long, Action>(source));
        actions = Collections.unmodifiableList(new ArrayList<Action>(new LinkedHashSet<Action>(byIndex.values())));
        bindings = Collections.unmodifiableMap(new LinkedHashMap<Long, Binding>(boundTargets));
    }
    /** 成员冻结的核对目标；未绑定时为 null。 */
    public Binding binding(long index) {
        if (index < 0L || index >= volume) throw new IndexOutOfBoundsException("Placement action index: " + index);
        return bindings.get(Long.valueOf(index));
    }
    public Action actionAt(long index) {
        if (index < 0L || index >= volume) throw new IndexOutOfBoundsException("Placement action index: " + index);
        return byIndex.get(Long.valueOf(index));
    }
    public List<Action> actions() { return actions; }
}
