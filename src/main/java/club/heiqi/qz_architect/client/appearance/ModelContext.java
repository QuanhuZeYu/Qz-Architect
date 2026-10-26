package club.heiqi.qz_architect.client.appearance;

/** 邻接使用蓝图坐标；几何始终输出当前格位局部坐标，不绑定存储分区。 */
final class ModelContext {
    private final long x,y,z;
    ModelContext(long x,long y,long z){this.x=x;this.y=y;this.z=z;}
    long getLocalX(){return x;}
    long getLocalY(){return y;}
    long getLocalZ(){return z;}
}
