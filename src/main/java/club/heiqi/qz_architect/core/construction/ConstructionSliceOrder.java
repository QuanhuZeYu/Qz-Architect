package club.heiqi.qz_architect.core.construction;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 与 ConstructionOrder 相同的世界层序，提供直接磁盘桶编号；层内次序不作保证。
 * 方向在编号中归一化，因此消费端只递增桶号。区块模式先完整推进竖向柱体。 */
public final class ConstructionSliceOrder {
    private final int axis;
    private final boolean reverse,chunks;
    private final long[] min=new long[3],max=new long[3];
    private final long minChunkX,minChunkZ,countX,countZ,count;
    public ConstructionSliceOrder(InstanceFacts facts){
        axis=facts.construction.axis.ordinal();reverse=facts.construction.reverse;chunks=facts.construction.chunkSlices;
        long[] a=facts.transform.cell(0,0,0),b=facts.transform.cell(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);
        for(int i=0;i<3;i++){min[i]=Math.min(a[i],b[i]);max[i]=Math.max(a[i],b[i]);}
        minChunkX=Math.floorDiv(min[0],16);minChunkZ=Math.floorDiv(min[2],16);
        countX=Math.addExact(Math.subtractExact(Math.floorDiv(max[0],16),minChunkX),1);
        countZ=Math.addExact(Math.subtractExact(Math.floorDiv(max[2],16),minChunkZ),1);
        count=chunks?Math.multiplyExact(Math.multiplyExact(countX,countZ),axis==1?extent(1):16):extent(axis);
    }
    private long extent(int i){return Math.addExact(Math.subtractExact(max[i],min[i]),1);}
    public long count(){return count;}
    public long slice(long x,long y,long z){
        long coordinate=axis==0?x:axis==1?y:z;
        if(x<min[0]||x>max[0]||y<min[1]||y>max[1]||z<min[2]||z>max[2])throw new IllegalArgumentException("分层坐标超出实例");
        if(!chunks)return reverse?max[axis]-coordinate:coordinate-min[axis];
        long cx=Math.floorDiv(x,16)-minChunkX,cz=Math.floorDiv(z,16)-minChunkZ;
        long column,inside,width;
        if(axis==0){column=Math.addExact(Math.multiplyExact(reverse?countX-1-cx:cx,countZ),cz);inside=reverse?15-Math.floorMod(x,16):Math.floorMod(x,16);width=16;}
        else if(axis==2){column=Math.addExact(Math.multiplyExact(reverse?countZ-1-cz:cz,countX),cx);inside=reverse?15-Math.floorMod(z,16):Math.floorMod(z,16);width=16;}
        else{column=Math.addExact(Math.multiplyExact(cx,countZ),cz);inside=reverse?max[1]-y:y-min[1];width=extent(1);}
        return Math.addExact(Math.multiplyExact(column,width),inside);
    }
}
