package club.heiqi.qz_architect.client;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 一个渲染分区持有一份静态顶点和动态索引；移动实例只改变矩阵，不重建几何。 */
final class PreviewSection {
    static final int STRIDE = 10 * Float.BYTES;
    private final double ox,oy,oz;
    private FloatBuffer vertices;
    private final IntBuffer indices;
    private OrderedFace[] order,scratch;
    private final List<PreviewBackend.Face> faces;
    final java.util.Set<PreviewPart.Key> cells=new java.util.LinkedHashSet<>();
    private int buildCursor,phase,cursor,width,left,mid,end,i,j,k,pendingCount;
    private double lx,ly,lz,sortX,sortY,sortZ;
    private final FloatBuffer matrix=BufferUtils.createFloatBuffer(16);
    private SpatialTransform transform;
    private PreviewSession session;
    private int[] basis;
    private double wx,wy,wz;
    private long cameraX=Long.MIN_VALUE,cameraY,cameraZ,completionRevision=-1;
    private PreviewSession.Mode mode;
    private int vertexBuffer,indexBuffer,indexCount;
    private boolean indicesDirty,reversed;
    double distance;
    float opacity;

    PreviewSection(PreviewPart.Key key,List<PreviewBackend.Face> faces){
        ox=key.x*PreviewPart.EDGE;oy=key.y*PreviewPart.EDGE;oz=key.z*PreviewPart.EDGE;
        vertices=BufferUtils.createFloatBuffer(Math.multiplyExact(faces.size(),40));
        indices=BufferUtils.createIntBuffer(Math.multiplyExact(faces.size(),4));
        this.faces=faces;order=new OrderedFace[faces.size()];scratch=new OrderedFace[faces.size()];
    }
    boolean build(long deadline){
        while(buildCursor<faces.size()){
            if(System.nanoTime()>=deadline)return false;
            PreviewBackend.Face face=faces.get(buildCursor);
            if(face.cell!=null)cells.add(face.cell);
            order[buildCursor]=new OrderedFace(face,buildCursor);buildCursor++;
            for(int i=0;i<4;i++){
                vertices.put(face.placeholder?0:face.uv[i*2]).put(face.placeholder?0:face.uv[i*2+1]).put(face.placeholder?1:0);
                if(face.placeholder)vertices.put(1).put(.15f).put(.7f).put(1);
                else for(int c=0;c<4;c++)vertices.put(face.colors[i*4+c]);
                vertices.put((float)(face.vertices[i*3]-ox)).put((float)(face.vertices[i*3+1]-oy)).put((float)(face.vertices[i*3+2]-oz));
            }
        }
        vertices.flip();return true;
    }

    void prepare(PreviewSession session,double cx,double cy,double cz){
        this.session=session;
        if(transform!=session.transform){
            transform=session.transform;basis=transform.basis();
            double[] origin=transform.point(ox,oy,oz);wx=origin[0];wy=origin[1];wz=origin[2];
            matrix.clear();
            int parity=1;
            for(int i=0;i<3;i++){
                if(basis[i]<0)parity=-parity;
                for(int j=i+1;j<3;j++)if(Math.abs(basis[i])>Math.abs(basis[j]))parity=-parity;
            }
            reversed=parity<0;
            for(int column=0;column<4;column++)for(int row=0;row<4;row++)
                matrix.put(column<3&&row<3&&Math.abs(basis[row])-1==column?(basis[row]<0?-1:1):column==3&&row==3?1:0);
            matrix.flip();
        }
        double dx=cx-wx,dy=cy-wy,dz=cz-wz;
        lx=local(0,dx,dy,dz)+ox;ly=local(1,dx,dy,dz)+oy;lz=local(2,dx,dy,dz)+oz;
        // 分区之间由中心距离排序；分区内部的透明面顺序保存在索引中。
        double half=PreviewPart.EDGE*.5;
        distance=squared(dx-(basis[0]<0?-half:half),dy-(basis[1]<0?-half:half),dz-(basis[2]<0?-half:half));
        opacity=session.opacity;
        matrix.put(12,(float)(wx-cx));matrix.put(13,(float)(wy-cy));matrix.put(14,(float)(wz-cz));
    }
    /** 重排只修改候选索引；预算耗尽时保留 GPU 上的上一份有效顺序。 */
    void advanceOrder(long deadline){
        if(indicesDirty)return;
        if(phase==0){
            long x=(long)Math.floor(lx),y=(long)Math.floor(ly),z=(long)Math.floor(lz);
            if(x==cameraX&&y==cameraY&&z==cameraZ&&mode==session.mode
                &&(mode!=PreviewSession.Mode.BLOCKS||completionRevision==session.completionRevision))return;
            cameraX=x;cameraY=y;cameraZ=z;mode=session.mode;completionRevision=session.completionRevision;
            sortX=lx;sortY=ly;sortZ=lz;cursor=0;phase=1;
        }
        while(System.nanoTime()<deadline){
            if(phase==1){
                if(cursor<order.length){OrderedFace face=order[cursor++];face.distance=squared(face.x-sortX,face.y-sortY,face.z-sortZ);continue;}
                width=1;left=0;k=-1;phase=2;
            }
            if(phase==2){
                if(width>=order.length){indices.clear();cursor=0;phase=3;continue;}
                if(left>=order.length){OrderedFace[] swap=order;order=scratch;scratch=swap;width*=2;left=0;k=-1;continue;}
                if(k<0){mid=Math.min(left+width,order.length);end=Math.min(left+width*2,order.length);i=left;j=mid;k=left;}
                if(k<end){scratch[k++]=i<mid&&(j>=end||order[i].distance>=order[j].distance)?order[i++]:order[j++];continue;}
                left=end;k=-1;continue;
            }
            if(phase==3){
                // 完成事实变化只重做过滤，不丢弃已经完成的距离计算和排序。
                if(mode!=session.mode||completionRevision!=session.completionRevision){mode=session.mode;completionRevision=session.completionRevision;indices.clear();cursor=0;}
                if(cursor<order.length){
                    OrderedFace ordered=order[cursor++];PreviewBackend.Face face=ordered.face;
                    if(mode==PreviewSession.Mode.BLOCKS&&(face.cell!=null?session.completed.contains(face.cell):session.completedEntities.contains(face.entity)))continue;
                    for(int vertex=0;vertex<4;vertex++)indices.put(ordered.index*4+vertex);
                    continue;
                }
                indices.flip();pendingCount=indices.remaining();indicesDirty=true;phase=0;return;
            }
        }
    }
    private double local(int axis,double x,double y,double z){
        for(int row=0;row<3;row++)if(Math.abs(basis[row])-1==axis)return (basis[row]<0?-1:1)*(row==0?x:row==1?y:z);
        throw new IllegalStateException("非法预览轴映射");
    }
    private static double squared(double x,double y,double z){return x*x+y*y+z*z;}
    void upload(long deadline){
        if(!indicesDirty||System.nanoTime()>=deadline)return;
        if(vertexBuffer==0){
            vertexBuffer=GL15.glGenBuffers();indexBuffer=GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,vertexBuffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER,vertices,GL15.GL_STATIC_DRAW);vertices=null;
        }
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER,indexBuffer);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER,indices,GL15.GL_DYNAMIC_DRAW);
        indexCount=pendingCount;indicesDirty=false;
    }
    boolean draw(){
        if(indexCount==0)return false;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,vertexBuffer);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER,indexBuffer);
        GL11.glTexCoordPointer(3,GL11.GL_FLOAT,STRIDE,0L);GL11.glColorPointer(4,GL11.GL_FLOAT,STRIDE,3L*Float.BYTES);
        GL11.glVertexPointer(3,GL11.GL_FLOAT,STRIDE,7L*Float.BYTES);
        GL11.glFrontFace(reversed?GL11.GL_CW:GL11.GL_CCW);
        GL11.glPushMatrix();
        try{GL11.glMultMatrix(matrix);GL11.glDrawElements(GL11.GL_QUADS,indexCount,GL11.GL_UNSIGNED_INT,0L);}
        finally{GL11.glPopMatrix();}
        return true;
    }
    void close(){
        if(vertexBuffer!=0)GL15.glDeleteBuffers(vertexBuffer);
        if(indexBuffer!=0)GL15.glDeleteBuffers(indexBuffer);
        vertexBuffer=indexBuffer=0;
    }
    private static final class OrderedFace {
        final PreviewBackend.Face face;
        final int index;
        final double x,y,z;
        double distance;
        OrderedFace(PreviewBackend.Face face,int index){
            this.face=face;this.index=index;
            x=(face.vertices[0]+face.vertices[3]+face.vertices[6]+face.vertices[9])*.25;
            y=(face.vertices[1]+face.vertices[4]+face.vertices[7]+face.vertices[10])*.25;
            z=(face.vertices[2]+face.vertices[5]+face.vertices[8]+face.vertices[11])*.25;
        }
    }
}
