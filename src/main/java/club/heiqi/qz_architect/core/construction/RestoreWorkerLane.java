package club.heiqi.qz_architect.core.construction;

import java.util.ArrayDeque;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Predicate;

/** 每个恢复会话只有一个后台所有者；每片结束优先确认宿主已提交的批次，再续读。
 * 票据各自保留交接时钟，切片重排不阻塞 worker，也不会覆盖其它批次的测量。 */
final class RestoreWorkerLane {
    static final class Ticket<T> {
        final CompletableFuture<T> result=new CompletableFuture<>();
        final long submitted;
        volatile long ready;
        Ticket(long submitted){this.submitted=submitted;}
    }
    private final ExecutorService worker;
    private final ConstructionMeasurement measurement;
    private final Runnable wake;
    private final ArrayDeque<Runnable> urgent=new ArrayDeque<>(),normal=new ArrayDeque<>();
    private boolean scheduled;

    RestoreWorkerLane(ExecutorService worker,ConstructionMeasurement measurement,Runnable wake){
        this.worker=worker;this.measurement=measurement;this.wake=wake;
    }
    <T> Ticket<T> submit(Callable<T> task,Predicate<T> repeat,int kind,boolean priority,boolean cleanup){
        Ticket<T> ticket=new Ticket<>(measurement.stamp());
        Runnable step=new Runnable(){
            private long queued=ticket.submitted;
            @Override public void run(){
                long start=measurement.stamp();T value=null;Throwable failure=null;
                try{value=task.call();}catch(Throwable error){failure=error;}
                finally{measurement.background(queued,start,System.nanoTime(),kind);}
                if(failure==null){
                    try{if(repeat.test(value)){queued=measurement.stamp();enqueue(this,priority,cleanup,ticket);return;}}
                    catch(Throwable error){failure=error;}
                }
                ticket.ready=System.nanoTime();
                if(failure==null)ticket.result.complete(value);else ticket.result.completeExceptionally(failure);
                wake.run();
            }
        };
        enqueue(step,priority,cleanup,ticket);return ticket;
    }
    private synchronized void enqueue(Runnable step,boolean priority,boolean cleanup,Ticket<?> ticket){
        (priority?urgent:normal).addLast(step);
        if(scheduled)return;
        scheduled=true;
        try{worker.execute(this::runOne);}
        catch(RuntimeException rejected){
            if(cleanup)ForkJoinPool.commonPool().execute(this::runOne);
            else{(priority?urgent:normal).removeLastOccurrence(step);scheduled=false;ticket.ready=System.nanoTime();ticket.result.completeExceptionally(rejected);wake.run();}
        }
    }
    private void runOne(){
        Runnable step;
        synchronized(this){step=!urgent.isEmpty()?urgent.pollFirst():normal.pollFirst();}
        try{if(step!=null)step.run();}
        finally{
            synchronized(this){
                if(urgent.isEmpty()&&normal.isEmpty())scheduled=false;
                else{
                    // 已接受的任务即使执行器开始关闭也必须排尾，不能丢掉拥有 reader 的续片。
                    try{worker.execute(this::runOne);}catch(RuntimeException rejected){ForkJoinPool.commonPool().execute(this::runOne);}
                }
            }
        }
    }
    void accepted(Ticket<?> ticket){measurement.accepted(ticket.submitted,ticket.ready);}
}
