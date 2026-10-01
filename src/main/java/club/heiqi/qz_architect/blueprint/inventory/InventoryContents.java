package club.heiqi.qz_architect.blueprint.inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 一次库存观察的不可变槽位快照；空槽与未观察槽位保持不同语义。 */
public final class InventoryContents {
    private final List<Slot> slots;
    private final long totalPresentCount;

    public InventoryContents(List<Slot> slots) {
        Objects.requireNonNull(slots, "slots");
        ArrayList<Slot> ordered = new ArrayList<Slot>(slots.size());
        Set<ContentId> identities = new HashSet<ContentId>();
        long total = 0L;
        for (Slot slot : slots) {
            Slot value = Objects.requireNonNull(slot, "slot");
            if (!identities.add(value.slot())) {
                throw new IllegalArgumentException("Duplicate inventory slot: " + value.slot());
            }
            if (value.kind() == Slot.Kind.PRESENT) {
                try {
                    total = Math.addExact(total, value.count());
                } catch (ArithmeticException overflow) {
                    throw new ArithmeticException("Inventory present count overflow");
                }
            }
            ordered.add(value);
        }
        Collections.sort(ordered, new Comparator<Slot>() {
            @Override public int compare(Slot left, Slot right) { return left.slot().compareTo(right.slot()); }
        });
        this.slots = Collections.unmodifiableList(ordered);
        this.totalPresentCount = total;
    }

    public List<Slot> slots() { return slots; }
    public List<Slot> getSlots() { return slots; }
    public Slot slot(ContentId slot) {
        Objects.requireNonNull(slot, "slot");
        for (Slot value : slots) if (value.slot().equals(slot)) return value;
        return null;
    }
    public Slot getSlot(ContentId slot) { return slot(slot); }
    public long totalPresentCount() { return totalPresentCount; }
    public long getTotalPresentCount() { return totalPresentCount; }
    public boolean isComplete() {
        for (Slot slot : slots) if (slot.kind() == Slot.Kind.UNOBSERVED) return false;
        return true;
    }
    public boolean hasUnobserved() { return !isComplete(); }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof InventoryContents && slots.equals(((InventoryContents) other).slots);
    }
    @Override public int hashCode() { return slots.hashCode(); }
    @Override public String toString() { return "InventoryContents" + slots; }

    public static final class Slot {
        public enum Kind { EMPTY, PRESENT, UNOBSERVED }

        private final ContentId slot;
        private final BlueprintContent item;
        private final long count;
        private final Kind kind;

        private Slot(ContentId slot, BlueprintContent item, long count, Kind kind) {
            this.slot = Objects.requireNonNull(slot, "slot");
            this.item = item;
            this.count = count;
            this.kind = Objects.requireNonNull(kind, "kind");
        }

        public static Slot empty(ContentId slot) { return new Slot(slot, null, 0L, Kind.EMPTY); }
        public static Slot present(ContentId slot, BlueprintContent item, long count) {
            Objects.requireNonNull(item, "item");
            if (item.isEmpty()) throw new IllegalArgumentException("Present inventory slot cannot contain empty content");
            if (count <= 0L) throw new IllegalArgumentException("Present inventory count must be positive");
            return new Slot(slot, item, count, Kind.PRESENT);
        }
        public static Slot unobserved(ContentId slot) { return new Slot(slot, null, 0L, Kind.UNOBSERVED); }

        public ContentId slot() { return slot; }
        public ContentId getSlot() { return slot; }
        public Kind kind() { return kind; }
        public Kind getKind() { return kind; }
        public BlueprintContent item() {
            if (kind != Kind.PRESENT) throw new IllegalStateException("Only PRESENT inventory slots have an item");
            return item;
        }
        public BlueprintContent getItem() { return item(); }
        public long count() {
            if (kind != Kind.PRESENT) throw new IllegalStateException("Only PRESENT inventory slots have a count");
            return count;
        }
        public long getCount() { return count(); }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Slot)) return false;
            Slot that = (Slot) other;
            return count == that.count && slot.equals(that.slot) && kind == that.kind
                && Objects.equals(item, that.item);
        }
        @Override public int hashCode() { return Objects.hash(slot, item, count, kind); }
        @Override public String toString() { return "Slot[" + slot + "," + kind + "," + count + "]"; }
    }
}
