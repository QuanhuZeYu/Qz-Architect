package club.heiqi.qz_architect.client;

import java.nio.DoubleBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import club.heiqi.qz_architect.core.capture.CaptureProgress;

/** 捕获空间反馈：tick 准备 CPU 顶点，render 只回放批次；不持有世界或 GPU 资源。 */
final class CaptureSelectionRenderer implements Runnable {
    // 世界标记独立于面板主题；颜色、线型与透明度集中在此，线型同时表达状态。
    private static final Style PENDING=new Style(.86f,.42f,.43f,.055f,(short)0x1111);
    private static final Style STARTED=new Style(1f,.69f,.24f,.09f,(short)0x0F0F);
    private static final Style COMPLETED=new Style(.25f,.8f,.65f,.045f,(short)0xFFFF);
    private static final Style CORNER_A=new Style(1f,.78f,.3f,0,(short)0xFFFF);
    private static final Style CORNER_B=new Style(.35f,.8f,1f,0,(short)0xFFFF);
    private final Geometry pending=new Geometry(PENDING),started=new Geometry(STARTED),completed=new Geometry(COMPLETED);
    private final Geometry cornerA=new Geometry(CORNER_A),cornerB=new Geometry(CORNER_B);
    private final Geometry[] geometry={pending,started,completed,cornerA,cornerB};
    private long minX,minY,minZ,sizeX,sizeY,sizeZ,completedUnits=-1,startedUnits=-1;
    private long cameraX,cameraY,cameraZ,windowX,windowY,windowZ;
    private int radius;
    private ToolController.Selection selection;
    private boolean prepared,rebuildRegions;
    private double cx,cy,cz;
    private float scale;

    void clear(){selection=null;prepared=false;}
    boolean prepared(){return prepared;}

    void prepare(ToolController.Selection next,CaptureProgress progress,double eyeX,double eyeY,double eyeZ,int range){
        if(next.first==null){clear();return;}
        long[] a=next.first,b=next.second==null?a:next.second;
        long x=Math.min(a[0],b[0]),y=Math.min(a[1],b[1]),z=Math.min(a[2],b[2]);
        long sx=Math.max(a[0],b[0])-x+1,sy=Math.max(a[1],b[1])-y+1,sz=Math.max(a[2],b[2])-z+1;
        // 作业范围必须与当前冻结选区吻合；旧草稿或异步回执不能把新选区染成旧进度。
        boolean current=progress!=null&&progress.minX==x&&progress.minY==y&&progress.minZ==z
            &&progress.sizeX==sx&&progress.sizeY==sy&&progress.sizeZ==sz;
        long done=current?progress.completedUnits:0,begun=current?progress.startedUnits:0;
        long qx=(long)Math.floor((eyeX-x)/CaptureProgress.UNIT_SIZE),qy=(long)Math.floor((eyeY-y)/CaptureProgress.UNIT_SIZE),qz=(long)Math.floor((eyeZ-z)/CaptureProgress.UNIT_SIZE);
        if(prepared&&selection==next&&done==completedUnits&&begun==startedUnits&&qx==cameraX&&qy==cameraY&&qz==cameraZ&&range==radius)return;
        rebuildRegions=!prepared||selection!=next||done!=completedUnits||begun!=startedUnits;
        selection=next;minX=x;minY=y;minZ=z;sizeX=sx;sizeY=sy;sizeZ=sz;
        completedUnits=done;startedUnits=begun;cameraX=qx;cameraY=qy;cameraZ=qz;radius=range;
        windowX=qx*CaptureProgress.UNIT_SIZE;windowY=qy*CaptureProgress.UNIT_SIZE;windowZ=qz*CaptureProgress.UNIT_SIZE;
        for(Geometry part:geometry)part.clear(rebuildRegions);
        if(current){
            interval(completed,0,done,progress.unitsY(),progress.unitsZ());
            interval(started,done,begun,progress.unitsY(),progress.unitsZ());
            interval(pending,begun,progress.totalUnits,progress.unitsY(),progress.unitsZ());
        }else region(pending,0,0,0,sx,sy,sz);
        if(rebuildRegions){corner(cornerA,a);if(next.second!=null)corner(cornerB,b);}
        for(Geometry part:geometry)part.finish(rebuildRegions);prepared=true;
    }

    /** x 最慢、z 其次、y 最快；贪心取完整 x 平面、z 列或 y 段，每区间至多五个长方体。 */
    private void interval(Geometry target,long first,long end,long ny,long nz){
        long plane=ny*nz;
        while(first<end){
            long x=first/plane,z=first%plane/ny,y=first%ny,remaining=end-first;
            long dx=1,dy=ny,dz=1,count;
            if(y!=0||remaining<ny){dy=Math.min(ny-y,remaining);count=dy;}
            else if(z!=0||remaining<plane){dz=Math.min(nz-z,remaining/ny);count=dz*ny;}
            else{dx=remaining/plane;dz=nz;count=dx*plane;}
            region(target,x*CaptureProgress.UNIT_SIZE,y*CaptureProgress.UNIT_SIZE,z*CaptureProgress.UNIT_SIZE,
                Math.min(sizeX,(x+dx)*CaptureProgress.UNIT_SIZE),Math.min(sizeY,(y+dy)*CaptureProgress.UNIT_SIZE),Math.min(sizeZ,(z+dz)*CaptureProgress.UNIT_SIZE));
            first+=count;
        }
    }
    private void corner(Geometry target,long[] point){
        long x=point[0]-minX,y=point[1]-minY,z=point[2]-minZ;
        edges(target.edges,x-.004,y-.004,z-.004,x+1.004,y+1.004,z+1.004);
    }
    private void region(Geometry target,long x,long y,long z,long ex,long ey,long ez){
        // 不按内部单元展开。所有状态体积与前沿边界都保留，包括距离较远的已开始范围。
        if(rebuildRegions){
            edges(target.edges,x-.002,y-.002,z-.002,ex+.002,ey+.002,ez+.002);
            face(target.fill,0,x,y,z,ey,ez);face(target.fill,0,ex,y,z,ey,ez);
            face(target.fill,1,y,x,z,ex,ez);face(target.fill,1,ey,x,z,ex,ez);
            face(target.fill,2,z,x,y,ex,ey);face(target.fill,2,ez,x,y,ex,ey);
        }
        // 格网只覆盖可视距离内的表面和三个正交单元截面，相机跨单元才移动窗口。
        long lx=Math.max(x,windowX-radius),ly=Math.max(y,windowY-radius),lz=Math.max(z,windowZ-radius);
        long hx=Math.min(ex,windowX+radius),hy=Math.min(ey,windowY+radius),hz=Math.min(ez,windowZ+radius);
        if(lx>=hx||ly>=hy||lz>=hz)return;
        grid(target.grid,0,Math.max(lx,Math.min(hx,windowX)),ly,lz,hy,hz);
        grid(target.grid,1,Math.max(ly,Math.min(hy,windowY)),lx,lz,hx,hz);
        grid(target.grid,2,Math.max(lz,Math.min(hz,windowZ)),lx,ly,hx,hy);
        if(x>=lx&&x<=hx)grid(target.grid,0,x,ly,lz,hy,hz);
        if(ex>=lx&&ex<=hx&&ex!=x)grid(target.grid,0,ex,ly,lz,hy,hz);
        if(y>=ly&&y<=hy)grid(target.grid,1,y,lx,lz,hx,hz);
        if(ey>=ly&&ey<=hy&&ey!=y)grid(target.grid,1,ey,lx,lz,hx,hz);
        if(z>=lz&&z<=hz)grid(target.grid,2,z,lx,ly,hx,hy);
        if(ez>=lz&&ez<=hz&&ez!=z)grid(target.grid,2,ez,lx,ly,hx,hy);
    }
    private static void grid(Vertices target,int axis,long fixed,long a,long b,long ea,long eb){
        int unit=CaptureProgress.UNIT_SIZE;
        for(long value=(a+unit-1)/unit*unit;value<=ea;value+=unit){point(target,axis,fixed,value,b);point(target,axis,fixed,value,eb);}
        for(long value=(b+unit-1)/unit*unit;value<=eb;value+=unit){point(target,axis,fixed,a,value);point(target,axis,fixed,ea,value);}
    }
    private static void face(Vertices target,int axis,double fixed,double a,double b,double ea,double eb){
        point(target,axis,fixed,a,b);point(target,axis,fixed,ea,b);point(target,axis,fixed,ea,eb);point(target,axis,fixed,a,eb);
    }
    private static void point(Vertices target,int axis,double fixed,double a,double b){
        if(axis==0)target.put(fixed,a,b);else if(axis==1)target.put(a,fixed,b);else target.put(a,b,fixed);
    }
    private static void edges(Vertices target,double x,double y,double z,double ex,double ey,double ez){
        for(int axis=0;axis<3;axis++)for(int bits=0;bits<4;bits++)for(int end=0;end<2;end++){
            double px=(axis==0?end:bits&1)==0?x:ex;
            double py=(axis==1?end:axis==0?bits&1:(bits>>1)&1)==0?y:ey;
            double pz=(axis==2?end:(bits>>1)&1)==0?z:ez;target.put(px,py,pz);
        }
    }
    void camera(double x,double y,double z,float widthScale){cx=x;cy=y;cz=z;scale=widthScale;}

    /** 由 PreviewBackend.StateScope 包裹；client array 与矩阵也在自身作用域恢复。 */
    @Override public void run(){
        if(!prepared)return;
        int binding=GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING),texture=GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);GL11.glPushMatrix();
        try{
            GL11.glDisable(GL11.GL_TEXTURE_2D);GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_ALPHA_TEST);GL11.glDisable(GL11.GL_LINE_SMOOTH);
            GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glTranslated(minX-cx,minY-cy,minZ-cz);GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,0);
            int units=GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            for(int unit=0;unit<units;unit++){GL13.glClientActiveTexture(GL13.GL_TEXTURE0+unit);GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);}
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);GL11.glDisableClientState(GL11.GL_INDEX_ARRAY);GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
            GL11.glDisable(GL11.GL_CULL_FACE);GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);GL11.glDisable(GL11.GL_POLYGON_OFFSET_LINE);
            GL11.glDepthFunc(GL11.GL_LEQUAL);GL11.glDisable(GL11.GL_LINE_STIPPLE);
            for(Geometry part:geometry){part.style.color(part.style.fillAlpha);part.fill.draw(GL11.GL_QUADS);}
            for(Geometry part:geometry){
                GL11.glDepthFunc(GL11.GL_GREATER);GL11.glEnable(GL11.GL_LINE_STIPPLE);
                GL11.glLineStipple(Math.max(1,Math.round(scale)),part.style.hiddenPattern);
                GL11.glLineWidth(2.5f*scale);GL11.glColor4f(.025f,.03f,.035f,.5f);part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(1.2f*scale);part.style.color(.6f);part.edges.draw(GL11.GL_LINES);
                GL11.glDepthFunc(GL11.GL_LEQUAL);lineStyle(part.style);
                GL11.glLineWidth(3.5f*scale);GL11.glColor4f(.025f,.03f,.035f,.9f);part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(1.8f*scale);part.style.color(.95f);part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(scale);part.style.color(.4f);part.grid.draw(GL11.GL_LINES);
            }
        }finally{
            try{GL11.glPopMatrix();}finally{try{GL11.glPopClientAttrib();}finally{GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,binding);GL13.glClientActiveTexture(texture);}}
        }
    }
    private void lineStyle(Style style){
        if(style.pattern==(short)0xFFFF)GL11.glDisable(GL11.GL_LINE_STIPPLE);
        else{GL11.glEnable(GL11.GL_LINE_STIPPLE);GL11.glLineStipple(Math.max(1,Math.round(scale)),style.pattern);}
    }
    private static final class Style {
        final float red,green,blue,fillAlpha;final short pattern,hiddenPattern;
        Style(float red,float green,float blue,float fillAlpha,short pattern){
            this.red=red;this.green=green;this.blue=blue;this.fillAlpha=fillAlpha;this.pattern=pattern;
            hiddenPattern=pattern==(short)0xFFFF?(short)0x00FF:pattern==(short)0x1111?(short)0x0101:(short)0x0303;
        }
        void color(float alpha){GL11.glColor4f(red,green,blue,alpha);}
    }
    private static final class Geometry {
        final Style style;final Vertices fill=new Vertices(),edges=new Vertices(),grid=new Vertices();
        Geometry(Style style){this.style=style;}
        void clear(boolean volumes){if(volumes){fill.clear();edges.clear();}grid.clear();}
        void finish(boolean volumes){if(volumes){fill.finish();edges.finish();}grid.finish();}
    }
    /** 同一 CPU 存储反复填充；仅几何容量增长时分配，世界 render 不创建缓冲或顶点对象。 */
    private static final class Vertices {
        private DoubleBuffer data=BufferUtils.createDoubleBuffer(256);
        void clear(){data.clear();}
        void put(double x,double y,double z){
            if(data.remaining()<3){DoubleBuffer grown=BufferUtils.createDoubleBuffer(data.capacity()*2);data.flip();grown.put(data);data=grown;}
            data.put(x).put(y).put(z);
        }
        void finish(){data.flip();}
        void draw(int mode){if(data.hasRemaining()){GL11.glVertexPointer(3,0,data);GL11.glDrawArrays(mode,0,data.remaining()/3);}}
    }
}
