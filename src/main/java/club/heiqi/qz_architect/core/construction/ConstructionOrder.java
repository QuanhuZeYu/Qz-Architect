package club.heiqi.qz_architect.core.construction;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 世界方向的一格厚切片；区块模式先推进完整竖向柱体，内层段最多一乘四乘四格。 */
public final class ConstructionOrder {
    public static final class Box {public final long[] low,high;Box(long[] low,long[] high){this.low=low;this.high=high;}}
    private final InstanceFacts facts;private final long[] min=new long[3],max=new long[3],low=new long[3],high=new long[3],cursor=new long[3];private final int primary,second,third;private long chunkX,chunkZ;private boolean ended;
    public ConstructionOrder(InstanceFacts facts){this.facts=facts;primary=facts.construction.axis.ordinal();second=(primary+1)%3;third=(primary+2)%3;long[] a=facts.transform.cell(0,0,0),b=facts.transform.cell(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);for(int i=0;i<3;i++){min[i]=Math.min(a[i],b[i]);max[i]=Math.max(a[i],b[i]);}chunkX=Math.floorDiv(facts.construction.reverse&&primary==0?max[0]:min[0],16);chunkZ=Math.floorDiv(facts.construction.reverse&&primary==2?max[2]:min[2],16);reset();}
    private void reset(){System.arraycopy(min,0,low,0,3);System.arraycopy(max,0,high,0,3);if(facts.construction.chunkSlices){low[0]=Math.max(min[0],Math.multiplyExact(chunkX,16));high[0]=Math.min(max[0],Math.addExact(Math.multiplyExact(chunkX,16),15));low[2]=Math.max(min[2],Math.multiplyExact(chunkZ,16));high[2]=Math.min(max[2],Math.addExact(Math.multiplyExact(chunkZ,16),15));}System.arraycopy(low,0,cursor,0,3);if(facts.construction.reverse)cursor[primary]=high[primary];}
    public Box next(){if(ended)return null;long[] worldLow=cursor.clone(),worldHigh=cursor.clone();for(int axis=0;axis<3;axis++)if(axis!=primary)worldHigh[axis]=Math.min(high[axis],Math.addExact(cursor[axis],3));long[] a=facts.transform.inverseCell(worldLow[0],worldLow[1],worldLow[2]),b=facts.transform.inverseCell(worldHigh[0],worldHigh[1],worldHigh[2]),localLow=new long[3],localHigh=new long[3];for(int i=0;i<3;i++){localLow[i]=Math.min(a[i],b[i]);localHigh[i]=Math.max(a[i],b[i]);}advance();return new Box(localLow,localHigh);}
    private void advance(){if(cursor[third]<=high[third]-4){cursor[third]+=4;return;}cursor[third]=low[third];if(cursor[second]<=high[second]-4){cursor[second]+=4;return;}cursor[second]=low[second];if(facts.construction.reverse?cursor[primary]>low[primary]:cursor[primary]<high[primary]){cursor[primary]+=facts.construction.reverse?-1:1;return;}if(!facts.construction.chunkSlices){ended=true;return;}
        long xMin=Math.floorDiv(min[0],16),xMax=Math.floorDiv(max[0],16),zMin=Math.floorDiv(min[2],16),zMax=Math.floorDiv(max[2],16);
        if(primary==2){if(chunkX<xMax){chunkX++;reset();return;}chunkX=xMin;if(facts.construction.reverse?chunkZ>zMin:chunkZ<zMax){chunkZ+=facts.construction.reverse?-1:1;reset();return;}}
        else{if(chunkZ<zMax){chunkZ++;reset();return;}chunkZ=zMin;if(primary==0&&facts.construction.reverse?chunkX>xMin:chunkX<xMax){chunkX+=primary==0&&facts.construction.reverse?-1:1;reset();return;}}ended=true;
    }
}
