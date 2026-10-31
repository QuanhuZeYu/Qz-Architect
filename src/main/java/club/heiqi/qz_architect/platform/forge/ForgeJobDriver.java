package club.heiqi.qz_architect.platform.forge;

import club.heiqi.qz_architect.core.job.JobScheduler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

public final class ForgeJobDriver {

    private final JobScheduler scheduler;
    private final java.util.function.LongConsumer receive;
    private final java.util.function.Consumer<net.minecraft.world.WorldServer> save;
    private long maxHostNanos, hostNanos, ticks;

    public ForgeJobDriver(JobScheduler scheduler, java.util.function.LongConsumer receive) {
        this(scheduler, receive, world -> {});
    }

    public ForgeJobDriver(JobScheduler scheduler, java.util.function.LongConsumer receive,
        java.util.function.Consumer<net.minecraft.world.WorldServer> save) {
        this.save = save;
        this.scheduler = scheduler;
        this.receive = receive;
    }

    /** 前后台步骤各自使用动态配置的完整响应预算。 */
    public static long budgetNanos() {
        return Math.min(Math.max(1, Long.getLong("qz.architect.captureBudgetMillis", 20L)), 1000) * 1_000_000L;
    }

    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            // 回执处理与作业推进共用从此处起算的本轮预算。
            long start = System.nanoTime();
            long deadline = start + budgetNanos();
            try {
                receive.accept(deadline);
                scheduler.advance(deadline);
            } finally {
                long elapsed = System.nanoTime() - start;
                ticks++;
                hostNanos += elapsed;
                maxHostNanos = Math.max(maxHostNanos, elapsed);
            }
        }
    }

    @SubscribeEvent
    public void saved(net.minecraftforge.event.world.WorldEvent.Save event) {
        if (event.world instanceof net.minecraft.world.WorldServer) save.accept((net.minecraft.world.WorldServer) event.world);
    }

    public String describe() {
        return "宿主机会=" + ticks + "，宿主累计ns=" + hostNanos + "，最长宿主占用ns=" + maxHostNanos;
    }
}
