package club.heiqi.qz_architect.platform.forge;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import club.heiqi.qz_architect.core.job.JobScheduler;

public final class ForgeJobDriver {
    private final JobScheduler scheduler;
    private final Runnable receive;
    public ForgeJobDriver(JobScheduler scheduler, Runnable receive) { this.scheduler=scheduler; this.receive=receive; }
    @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            receive.run();
            // 预算每次读取，允许开发过程中通过属性调整；不累计闲置时间。
            long millis = Math.max(1, Long.getLong("qz.architect.captureBudgetMillis", 2L));
            scheduler.advance(System.nanoTime() + Math.min(millis, 1000) * 1_000_000L);
        }
    }
}
