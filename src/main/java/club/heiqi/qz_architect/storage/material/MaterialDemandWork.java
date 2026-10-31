package club.heiqi.qz_architect.storage.material;

/** 同一工作片共享时间与工作量软预算；单条记录解码和 provider 调用是不可拆分单元。 */
final class MaterialDemandWork {

    private final long deadline;
    private int remaining;
    private long used;

    MaterialDemandWork(long deadline, int maximum) {
        if (maximum <= 0) throw new IllegalArgumentException("材料工作片额度无效");
        this.deadline = deadline;
        remaining = maximum;
    }

    boolean available() {
        return remaining > 0 && System.nanoTime() < deadline;
    }

    boolean take() {
        if (!available()) return false;
        remaining--;
        used++;
        return true;
    }

    long used() {
        return used;
    }

    long deadline() {
        return deadline;
    }
}
