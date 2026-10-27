package club.heiqi.qz_architect.platform.forge;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import club.heiqi.qz_architect.core.job.JobScheduler;

public final class ForgeJobDriver {
    private final JobScheduler scheduler;
    private final java.util.function.LongConsumer receive;
    private long maxHostNanos,hostNanos,ticks;
    public ForgeJobDriver(JobScheduler scheduler, java.util.function.LongConsumer receive) { this.scheduler=scheduler; this.receive=receive; }
    /** 前后台步骤共用动态配置的完整响应预算；后台不继承宿主 tick 已消耗后的零头。 */
    public static long budgetNanos(){return Math.min(Math.max(1,Long.getLong("qz.architect.captureBudgetMillis",20L)),1000)*1_000_000L;}
    @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            // 回执与作业共享本轮预算，不能在预算起算前无界排空消息。
            long start = System.nanoTime();
            long deadline = start + budgetNanos();
            try{receive.accept(deadline);scheduler.advance(deadline);}
            finally{long elapsed=System.nanoTime()-start;ticks++;hostNanos+=elapsed;maxHostNanos=Math.max(maxHostNanos,elapsed);}
        }
    }
    public String describe(){return "宿主机会="+ticks+"，宿主累计ns="+hostNanos+"，最长宿主占用ns="+maxHostNanos;}
}
