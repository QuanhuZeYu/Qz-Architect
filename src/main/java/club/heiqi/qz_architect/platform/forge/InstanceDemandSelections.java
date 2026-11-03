package club.heiqi.qz_architect.platform.forge;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;

/** 宿主线程管理选择器的创建、复用和监听；完成快照的后台资源归材料缓存释放。 */
final class InstanceDemandSelections {

    private static final int MAX_SCANNING = 8;
    private final List<InstanceDemandSelection> selections = new ArrayList<>();
    private final Supplier<MaterialDemandResolver> resolver;
    private final LongSupplier contentRevision;
    private final Runnable wake;

    InstanceDemandSelections(Supplier<MaterialDemandResolver> resolver, LongSupplier contentRevision, Runnable wake) {
        this.resolver = resolver;
        this.contentRevision = contentRevision;
        this.wake = wake;
    }

    InstanceDemandSelection acquire(InstanceFacts facts, WorldServer world, Path progressRoot, boolean fresh) {
        releaseClosed();
        if (!fresh) for (InstanceDemandSelection value : selections)
            if (value.reusable(facts, progressRoot)) return value;
        // 额度只计算在途扫描；完成快照仍监听失效，供分页和再次打开时复用。
        if (scanning() >= MAX_SCANNING) throw new IllegalArgumentException("实例材料观察用途已达上限");
        MaterialDemandResolver current = resolver.get();
        MaterialDemandResolver.Snapshot fixed = current.snapshot();
        InstanceDemandSelection value = facts.construction.tracking == Tracking.STATIC
            ? new StaticInstanceDemandSelection(facts, progressRoot, fixed, current::revision, contentRevision, wake)
            : new DynamicInstanceDemandSelection(facts, world, progressRoot, fixed, current::revision, contentRevision, wake);
        selections.add(value);
        return value;
    }

    int scanning() {
        int count = 0;
        for (InstanceDemandSelection value : selections) if (value.scanning()) count++;
        return count;
    }

    void pumpHost(long deadline) {
        for (InstanceDemandSelection value : new ArrayList<>(selections)) value.pump(deadline);
        releaseClosed();
    }

    private void releaseClosed() {
        selections.removeIf(value -> {
            if (!value.closed()) return false;
            value.closeHost();
            return true;
        });
    }

    void closeHost() {
        for (InstanceDemandSelection value : selections) value.closeHost();
        selections.clear();
    }
}
