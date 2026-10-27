package club.heiqi.qz_architect.core.construction;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Consumer;

/** 单轮、常量空间的可选采集器。只允许从轮次起点采集；关闭或版本变化后永不在本轮重启。
 * nanoTime 衡量占用而非 CPU 时间。后台交接延迟含排队、执行与宿主接收等待，不能与后台耗时相加。
 * 各阶段计数只在 apply 正常返回后增加；世界动作含预检、光照、通知和核验，不等同于方块数量。
 * fullRound 表示采集覆盖本轮直到终态，不代表业务 COMPLETE；失败和取消仍只计算实际完成动作。
 * prepare 包含来源读取、校验和临时清单写出，read 包含批次读取与解码；均非纯磁盘 I/O 时间。
 * 停机排尾的 queue 包括等待原后台任务退出；world 只含 apply，世界端口关闭计入 host。 */
public final class ConstructionMeasurement {
    private final BooleanSupplier enabled;
    private final LongSupplier revision;
    private final Consumer<String> log;
    private final String context;
    private final long initialRevision,started;
    private final long[] successful=new long[7],phaseNanos=new long[7];
    private boolean active,interrupted,finished;
    private long stoppedAt;
    private String diagnostics="";
    private long hostNanos,maxHostNanos,worldNanos,maxOperationNanos,prepareNanos,readNanos,cleanupNanos;
    private long queueNanos,readyNanos,handoffNanos,firstBlockNanos;

    public ConstructionMeasurement(BooleanSupplier enabled,LongSupplier revision,Consumer<String> log,String context){
        this.enabled=enabled;this.revision=revision;this.log=log;this.context=context;
        initialRevision=revision.getAsLong();active=enabled.getAsBoolean();started=System.nanoTime();
    }
    private boolean observe(){
        if(active&&(!enabled.getAsBoolean()||revision.getAsLong()!=initialRevision)){
            active=false;interrupted=true;stoppedAt=System.nanoTime();
            // 丢弃未完整覆盖的当前调用，只报告已闭合区间，不发布全程吞吐。
            emit("SAMPLING_STOPPED",stoppedAt,false);
        }
        return active;
    }
    public synchronized long stamp(){return observe()?System.nanoTime():0;}
    public synchronized void host(long start){
        if(start==0||!observe())return;
        long elapsed=System.nanoTime()-start;hostNanos+=elapsed;maxHostNanos=Math.max(maxHostNanos,elapsed);
    }
    public synchronized void operation(long start,int phase,boolean success){
        if(start==0||!observe())return;
        long now=System.nanoTime(),elapsed=now-start;worldNanos+=elapsed;maxOperationNanos=Math.max(maxOperationNanos,elapsed);
        if(phase==0&&success&&firstBlockNanos==0)firstBlockNanos=now-started;
        if(phase>=0&&phase<successful.length){phaseNanos[phase]+=elapsed;if(success)successful[phase]++;}
    }
    public synchronized void background(long queued,long start,long end,int kind){
        if(queued==0||start==0||!observe())return;
        queueNanos+=start-queued;
        if(kind==0)prepareNanos+=end-start;else if(kind==1)readNanos+=end-start;else cleanupNanos+=end-start;
    }
    public synchronized void accepted(long queued,long ready){
        if(queued==0||ready==0||!observe())return;
        long now=System.nanoTime();readyNanos+=now-ready;handoffNanos+=now-queued;
    }
    public synchronized void finish(String terminal,String diagnostics){
        this.diagnostics=diagnostics;finish(terminal);
    }
    public synchronized void finish(String terminal){
        if(finished)return;observe();finished=true;
        if(active){active=false;emit(terminal,System.nanoTime(),true);}
        else if(interrupted)emit(terminal,System.nanoTime(),false);
    }
    private static String rate(long count,long nanos){return nanos<=0?"n/a":Double.toString(count*1.0e9/nanos);}
    private void emit(String terminal,long now,boolean completeCoverage){
        long elapsed=now-started,count=0;for(long value:successful)count+=value;
        StringBuilder phases=new StringBuilder();
        for(int i=0;i<successful.length;i++){
            if(i!=0)phases.append(',');
            phases.append(i).append(':').append(successful[i]).append('@').append(phaseNanos[i]);
        }
        log.accept(context+" terminal="+terminal+" fullRound="+completeCoverage+" elapsedNs="+elapsed
            +" sampledElapsedNs="+(completeCoverage?elapsed:stoppedAt-started)+" samplingStopped="+interrupted
            +" successfulActions="+count+" successfulBlocks="+successful[0]+" successfulTiles="+successful[1]
            +" successfulEntities="+successful[2]+" phases(count@ns)="+phases+" hostNs="+hostNanos+" maxHostStepNs="+maxHostNanos
            +" worldNs="+worldNanos+" maxOperationNs="+maxOperationNanos+" prepareNs="+prepareNanos
            +" firstBlockNs="+firstBlockNanos+" readNs="+readNanos+" cleanupNs="+cleanupNanos+" queueNs="+queueNanos+" readyWaitNs="+readyNanos
            +" handoffNs="+handoffNanos+" actionsPerSecond="+(completeCoverage?rate(count,elapsed):"n/a")
            +" blocksPerSecond="+(completeCoverage?rate(successful[0],elapsed):"n/a")+(diagnostics.isEmpty()?"":" "+diagnostics));
    }
}
