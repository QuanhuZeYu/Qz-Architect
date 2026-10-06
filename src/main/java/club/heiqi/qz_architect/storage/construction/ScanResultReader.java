package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 每页只保留固定行数，读到EOF确认整个完成账本一致。坐标为蓝图本体坐标，不是世界坐标。
 * 扫描revision不是当前显示revision；固定空间、本体和实际扫描产物共同确定读取身份。
 */
public final class ScanResultReader {
    private ScanResultReader(){}
    public static ScanResults.Page read(Path path,UUID artifact,InstanceFacts facts,long cursor,int filter)throws IOException{
        return read(path,artifact,facts,cursor,filter,()->true);
    }
    public static ScanResults.Page read(Path path,UUID artifact,InstanceFacts facts,long cursor,int filter,java.util.function.BooleanSupplier active)throws IOException{
        return read(path,artifact,facts,cursor,filter,active,null);
    }
    public static ScanResults.Page read(Path path,UUID artifact,InstanceFacts facts,long cursor,int filter,java.util.function.BooleanSupplier active,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress)throws IOException{
        if(cursor<0)throw new IllegalArgumentException("扫描游标无效");ScanResults.filter(filter);
        try(ScanLedger.Reader reader=new ScanLedger.Reader(path)){
            if(!reader.complete||!reader.instance.equals(facts.id)||!reader.content.equals(facts.content)
                ||reader.dimension!=facts.dimension||reader.type!=facts.type||reader.sizeX!=facts.sizeX||reader.sizeY!=facts.sizeY||reader.sizeZ!=facts.sizeZ
                ||!Arrays.equals(reader.transform.basis(),facts.transform.basis()))throw new IOException("扫描账本与实例固定事实不符");
            for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())if(reader.transform.anchor(axis)!=facts.transform.anchor(axis))throw new IOException("扫描账本位置不符");
            if(cursor>reader.rows)throw new IOException("扫描结果游标超出当前账本");
            List<ScanResults.Row> rows=new ArrayList<>(ScanResults.MAX_ROWS);long[] counts=new long[4];long index=0,next=reader.rows;ScanLedger.Row row;
            while((row=reader.next())!=null){
                if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw new IOException("扫描结果读取已中断");
                boolean done=progress!=null&&progress.done(index);club.heiqi.qz_architect.core.construction.ScanJob.Status status=done?club.heiqi.qz_architect.core.construction.ScanJob.Status.SATISFIED:row.result.status;
                counts[status.ordinal()]++;
                if(index>=cursor&&(filter<0||status.ordinal()==filter)&&rows.size()<ScanResults.MAX_ROWS){
                    if(row.result.material!=null&&row.result.material.identity.getBytes(StandardCharsets.UTF_8).length>ScanResults.MAX_IDENTITY)throw new IOException("材料身份超过消息长度上限");
                    rows.add(new ScanResults.Row(index,row.target.x,row.target.y,row.target.z,ScanResults.bounded(row.part,ScanResults.MAX_PART),status,done?"":ScanResults.bounded(row.result.reason,ScanResults.MAX_REASON),done?null:row.result.material));next=index+1;
                }
                index++;
            }
            if(rows.size()<ScanResults.MAX_ROWS)next=reader.rows;
            return new ScanResults.Page(facts.id,artifact,ScanResults.Availability.READY,cursor,next,reader.rows,next<reader.rows,counts,rows,"");
        }
    }
}
