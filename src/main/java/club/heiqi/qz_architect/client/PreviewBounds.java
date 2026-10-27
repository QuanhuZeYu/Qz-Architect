package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 不变变换下复用实例角点，供距离判断和范围线绘制使用。 */
final class PreviewBounds {
    private final double[] corners=new double[24],minimum=new double[3],maximum=new double[3];
    private SpatialTransform transform;
    private long sx,sy,sz;
    void update(SpatialTransform next,long sizeX,long sizeY,long sizeZ){
        if(transform==next&&sx==sizeX&&sy==sizeY&&sz==sizeZ)return;
        transform=next;sx=sizeX;sy=sizeY;sz=sizeZ;
        for(int axis=0;axis<3;axis++){minimum[axis]=Double.POSITIVE_INFINITY;maximum[axis]=Double.NEGATIVE_INFINITY;}
        for(int corner=0;corner<8;corner++){
            double[] point=next.point((corner&1)==0?0:sx,(corner&2)==0?0:sy,(corner&4)==0?0:sz);
            for(int axis=0;axis<3;axis++){
                corners[corner*3+axis]=point[axis];minimum[axis]=Math.min(minimum[axis],point[axis]);maximum[axis]=Math.max(maximum[axis],point[axis]);
            }
        }
    }
    double coordinate(int corner,int axis){return corners[corner*3+axis];}
    double distanceSquared(double x,double y,double z){
        double dx=Math.max(0,Math.max(minimum[0]-x,x-maximum[0]));
        double dy=Math.max(0,Math.max(minimum[1]-y,y-maximum[1]));
        double dz=Math.max(0,Math.max(minimum[2]-z,z-maximum[2]));
        return dx*dx+dy*dy+dz*dz;
    }
}
