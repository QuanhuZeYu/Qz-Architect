package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** CPU外观指令由本仓回放；不进入原版RenderBlocks/TESR/Entity或Tessellator生命周期。 */
public final class PreviewBackend {
    private final club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance appearance=new club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance();
    private final StateScope state=new StateScope();
    private final List<DrawFace> commands=new ArrayList<>();
    private final PreviewVertexBatch batch=new PreviewVertexBatch();
    private static final int[][] VERTICES={{0,0,0,1,0,0,1,0,1,0,0,1},
        {0,1,1,1,1,1,1,1,0,0,1,0},
        {0,0,0,0,1,0,1,1,0,1,0,0},
        {1,0,1,1,1,1,0,1,1,0,0,1},
        {0,0,1,0,1,1,0,1,0,0,0,0},
        {1,0,0,1,1,0,1,1,1,1,0,1}};
    public Builder begin(PreviewPart part,PreviewSession session){return new Builder(part,session);}
    /** 客户端每cell让出；单cell材质解析不可抢占，预算是协作式截止而不是硬实时。 */
    public final class Builder {
        private final PreviewPart part;
        private final PreviewSession session;
        private final List<Face> faces=new ArrayList<>();
        private final Map<String,String> reasons=new LinkedHashMap<>();
        private int cursor,entityCursor;
        private Builder(PreviewPart part,PreviewSession session){this.part=part;this.session=session;}
        public boolean advance(long deadlineNanos){
            while(cursor<part.cells.size()){
                if(System.nanoTime()>=deadlineNanos)return false;
                cell(part.cells.get(cursor++));
            }
            while(entityCursor<part.entities.size()){
                if(System.nanoTime()>=deadlineNanos)return false;
                entity(part.entities.get(entityCursor++));
            }
            return true;
        }
        public Mesh finish(){
            if(cursor!=part.cells.size()||entityCursor!=part.entities.size())throw new IllegalStateException("局部外观尚未完成");
            if(part.entityReason!=null)reasons.put("entity-limit",part.entityReason);
            return new Mesh(faces,reasons);
        }
        private void entity(PreviewPart.EntityMark entity){
            String key=entity.droppedItem?(entity.item==null?"item-unknown":"minecraft:item"):"entity-unknown";
            reasons.put(key,club.heiqi.qz_architect.client.appearance.EntityAppearance.reason(entity));
            // 小盒为有理由的纯外观标记，避免以不存在的图集材质冒充原版物品模型。
            for(int side=0;side<12;side++)faces.add(new Face(club.heiqi.qz_architect.client.appearance.EntityAppearance.face(entity,side),null,true,null,entity.id));
        }
        private void cell(PreviewPart.Cell cell){
            PreviewPart.Key key=new PreviewPart.Key(cell.x,cell.y,cell.z);
            String problem=part.appearanceProblems.get(key);
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model=null;
            if(problem==null)try{
                model=appearance.compile(part,cell,session.mode==PreviewSession.Mode.TERRAIN);
            }catch(RuntimeException|LinkageError error){
                // 外观提供者失败必须暴露上下文，同时隔离单格，不能停止整个蓝图。
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error(
                    "预览单格外观失败 session="+session.id+" cell="+key+" contract="+cell.record.contract,error);
                problem="单格外观解释失败，详情见日志";
            }
            if(model==null){
                reasons.put(cell.record.contract,problem==null?"尚无该内容状态的外观解释":problem);
                for(int side=0;side<6;side++){
                    double[] vertices=new double[12];
                    for(int i=0;i<4;i++){
                        vertices[i*3]=cell.x+VERTICES[side][i*3];
                        vertices[i*3+1]=cell.y+VERTICES[side][i*3+1];
                        vertices[i*3+2]=cell.z+VERTICES[side][i*3+2];
                    }
                    faces.add(new Face(vertices,null,true,key,null));
                }
                return;
            }
            for(int first=0;first<model.getVertexCount();first+=4){
                double[] vertices=new double[12];float[] uv=new float[8],colors=new float[16];
                for(int i=0;i<4;i++){
                    vertices[i*3]=cell.x+model.get(first+i,0);
                    vertices[i*3+1]=cell.y+model.get(first+i,1);
                    vertices[i*3+2]=cell.z+model.get(first+i,2);
                    uv[i*2]=model.get(first+i,3);uv[i*2+1]=model.get(first+i,4);
                    for(int c=0;c<4;c++)colors[i*4+c]=model.get(first+i,5+c);
                }
                faces.add(new Face(vertices,uv,colors,key,null));
            }
        }
    }
    public void render(Collection<PreviewSession> sessions,double cx,double cy,double cz){
        commands.clear();
        try{
        for(PreviewSession s:sessions)if(s.active&&s.transform!=null&&s.opacity>0){
            for(Mesh mesh:s.meshes.values()){
                mesh.world(s.transform);
                for(DrawFace draw:mesh.worldFaces){
                    if(s.mode==PreviewSession.Mode.BLOCKS&&(draw.face.cell!=null?s.completed.contains(draw.face.cell):s.completedEntities.contains(draw.face.entity)))continue;
                    if(!draw.facing(cx,cy,cz))continue;
                    double x=draw.cx-cx,y=draw.cy-cy,z=draw.cz-cz;
                    draw.distance=x*x+y*y+z*z;draw.alpha=s.opacity;commands.add(draw);
                }
            }
        }
        commands.sort((a,b)->Double.compare(b.distance,a.distance));
        state.run(()->{
            GL11.glMatrixMode(GL11.GL_MODELVIEW);GL11.glPushMatrix();
            try{
                // 世界绘制事件已有相机旋转矩阵；顶点已减相机位置，不再叠加来源世界平移。
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthFunc(GL11.GL_LEQUAL);GL11.glDepthMask(false);
                GL11.glEnable(GL11.GL_BLEND);GL14.glBlendEquation(GL14.GL_FUNC_ADD);
                GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDisable(GL11.GL_LIGHTING);GL11.glEnable(GL11.GL_CULL_FACE);
                GL11.glCullFace(GL11.GL_BACK);GL11.glFrontFace(GL11.GL_CCW);
                GL11.glEnable(GL11.GL_ALPHA_TEST);GL11.glAlphaFunc(GL11.GL_GREATER,0);
                // 只取得平台注册纹理；几何绘制始终由自身backend执行。
                Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
                // 投影与已建造表面共面；仅将填充片元深度向相机偏移，保留世界遮挡与原始几何。
                GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);GL11.glPolygonOffset(-1f,-1f);
                batch.run(()->{
                    for(DrawFace draw:commands)batch.face(draw.vertices,draw.face.uv,draw.face.colors,draw.reversed,
                        draw.alpha,draw.face.placeholder,cx,cy,cz);
                });
                GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                for(PreviewSession s:sessions)if(s.active&&s.transform!=null&&s.opacity>0){
                    GL11.glColor4f(.3f,.8f,1,s.opacity);
                    GL11.glBegin(GL11.GL_LINES);try{for(int axis=0;axis<3;axis++)for(int bits=0;bits<4;bits++){
                        double[] a={0,0,0};int j=0;for(int k=0;k<3;k++)if(k!=axis){a[k]=((bits>>j++)&1)==0?0:(k==0?s.sx:k==1?s.sy:s.sz);}
                        for(int endpoint=0;endpoint<2;endpoint++){a[axis]=endpoint==0?0:(axis==0?s.sx:axis==1?s.sy:s.sz);
                            double[] p=s.transform.point(a[0],a[1],a[2]);GL11.glVertex3d(p[0]-cx,p[1]-cy,p[2]-cz);}
                    }}finally{GL11.glEnd();}
                }
            }finally{GL11.glPopMatrix();}
        });
        }finally{commands.clear();}
    }
    /** 选区由自身 backend 绘制；实线表示可见边，虚线表示地形遮挡后的范围。 */
    public void selection(long[] first,long[] second,double cx,double cy,double cz){
        if(first==null)return;
        state.run(()->{
            GL11.glDisable(GL11.GL_TEXTURE_2D);GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_ALPHA_TEST);GL11.glDisable(GL11.GL_LINE_SMOOTH);
            GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA);
            float scale=Math.max(1f,Minecraft.getMinecraft().displayHeight/720f);
            if(second!=null)selectionBox(first,second,cx,cy,cz,.55f,1f,.2f,scale);
            selectionBox(first,first,cx,cy,cz,1f,.75f,.1f,scale);
            if(second!=null)selectionBox(second,second,cx,cy,cz,.15f,.85f,1f,scale);
        });
    }
    private static void selectionBox(long[] first,long[] second,double cx,double cy,double cz,float r,float g,float b,float scale){
        // 遮挡边单独绘制，避免地形吞掉范围；深色衬边保证亮暗背景上的辨识度。
        GL11.glDepthFunc(GL11.GL_GREATER);GL11.glEnable(GL11.GL_LINE_STIPPLE);
        GL11.glLineStipple(Math.max(1,Math.round(scale)),(short)0x00FF);
        GL11.glLineWidth(3f*scale);GL11.glColor4f(.03f,.03f,.03f,.65f);box(first,second,cx,cy,cz);
        GL11.glLineWidth(1.5f*scale);GL11.glColor4f(r,g,b,.7f);box(first,second,cx,cy,cz);
        GL11.glDisable(GL11.GL_LINE_STIPPLE);GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glLineWidth(4f*scale);GL11.glColor4f(.03f,.03f,.03f,1f);box(first,second,cx,cy,cz);
        GL11.glLineWidth(2f*scale);GL11.glColor4f(r,g,b,1f);box(first,second,cx,cy,cz);
    }
    private static void box(long[] first,long[] second,double cx,double cy,double cz){
        // 边界略微外扩，保证贴着方块表面的选区边稳定；选区坐标与捕获范围保持原值。
        double minX=(double)Math.min(first[0],second[0])-cx-.002,maxX=(double)Math.max(first[0],second[0])+1-cx+.002;
        double minY=(double)Math.min(first[1],second[1])-cy-.002,maxY=(double)Math.max(first[1],second[1])+1-cy+.002;
        double minZ=(double)Math.min(first[2],second[2])-cz-.002,maxZ=(double)Math.max(first[2],second[2])+1-cz+.002;
        GL11.glBegin(GL11.GL_LINES);try{
            for(int axis=0;axis<3;axis++)for(int bits=0;bits<4;bits++)for(int end=0;end<2;end++){
                double x=(axis==0?end:bits&1)==0?minX:maxX;
                double y=(axis==1?end:axis==0?bits&1:(bits>>1)&1)==0?minY:maxY;
                double z=(axis==2?end:(bits>>1)&1)==0?minZ:maxZ;
                GL11.glVertex3d(x,y,z);
            }
        }finally{GL11.glEnd();}
    }
    /** 固定管线状态由attrib栈保存；program不在该栈中，必须单独恢复。 */
    private static final class StateScope {
        void run(Runnable draw){
            int matrix=GL11.glGetInteger(GL11.GL_MATRIX_MODE),unit=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int program=GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try{
                GL20.glUseProgram(0);
                // 世界lightmap不能参与自身外观回放；不读取或调用原版渲染器。
                GL13.glActiveTexture(GL13.GL_TEXTURE1);GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);GL11.glTexEnvi(GL11.GL_TEXTURE_ENV,GL11.GL_TEXTURE_ENV_MODE,GL11.GL_MODULATE);
                GL11.glDisable(GL11.GL_FOG);draw.run();
            }finally{
                try{GL20.glUseProgram(program);}
                finally{try{GL13.glActiveTexture(unit);GL11.glMatrixMode(matrix);}finally{GL11.glPopAttrib();}}
            }
        }
    }
    public static final class Mesh {
        final List<Face> faces;public final Map<String,String> reasons;
        final java.util.Set<PreviewPart.Key> cells = new java.util.LinkedHashSet<>();
        private SpatialTransform worldTransform;
        private final List<DrawFace> worldFaces=new ArrayList<>();
        Mesh(List<Face> faces,Map<String,String> reasons){
            this.faces=faces;this.reasons=Collections.unmodifiableMap(reasons);
            for(Face face:faces)if(face.cell!=null)cells.add(face.cell);
        }
        void world(SpatialTransform transform){
            if(worldTransform==transform)return;
            // 双面模型各提交一份正反面；背面剔除避免重复混合，镜像时同步反转绕序。
            int[] basis=transform.basis();int parity=1;
            for(int i=0;i<3;i++){
                if(basis[i]<0)parity=-parity;
                for(int j=i+1;j<3;j++)if(Math.abs(basis[i])>Math.abs(basis[j]))parity=-parity;
            }
            double[] origin=transform.point(0,0,0);
            if(worldFaces.isEmpty())for(Face face:faces)worldFaces.add(new DrawFace(face));
            for(DrawFace draw:worldFaces){double x=0,y=0,z=0;
                for(int i=0;i<4;i++){
                    // 带符号轴映射直接写入复用数组，抓取时不为每个顶点分配临时坐标。
                    for(int axis=0;axis<3;axis++)draw.vertices[i*3+axis]=origin[axis]
                        +(basis[axis]<0?-1:1)*draw.face.vertices[i*3+Math.abs(basis[axis])-1];
                    x+=draw.vertices[i*3];y+=draw.vertices[i*3+1];z+=draw.vertices[i*3+2];
                }
                draw.cx=x*.25;draw.cy=y*.25;draw.cz=z*.25;draw.reversed=parity<0;draw.normals();
            }
            worldTransform=transform;
        }
    }
    private static final class Face {
        final double[] vertices;final float[] uv,colors;final boolean placeholder;final PreviewPart.Key cell;final Long entity;
        Face(double[] vertices,float[] uv,boolean placeholder,PreviewPart.Key cell,Long entity){
            this.vertices=vertices;this.uv=uv;this.colors=null;this.placeholder=placeholder;this.cell=cell;this.entity=entity;
        }
        Face(double[] vertices,float[] uv,float[] colors,PreviewPart.Key cell,Long entity){
            this.vertices=vertices;this.uv=uv;this.colors=colors;this.placeholder=false;this.cell=cell;this.entity=entity;
        }
    }
    private static final class DrawFace {
        final double[] vertices=new double[12];final Face face;
        float alpha;double distance,cx,cy,cz;boolean reversed;
        double nx,ny,nz,mx,my,mz;
        DrawFace(Face face){this.face=face;}
        void normals(){
            double ax=vertices[3]-vertices[0],ay=vertices[4]-vertices[1],az=vertices[5]-vertices[2];
            double bx=vertices[6]-vertices[0],by=vertices[7]-vertices[1],bz=vertices[8]-vertices[2];
            double dx=vertices[9]-vertices[0],dy=vertices[10]-vertices[1],dz=vertices[11]-vertices[2];
            int sign=reversed?-1:1;
            nx=(ay*bz-az*by)*sign;ny=(az*bx-ax*bz)*sign;nz=(ax*by-ay*bx)*sign;
            mx=(by*dz-bz*dy)*sign;my=(bz*dx-bx*dz)*sign;mz=(bx*dy-by*dx)*sign;
        }
        boolean facing(double x,double y,double z){
            double dx=x-vertices[0],dy=y-vertices[1],dz=z-vertices[2];
            // 两个三角均背向才丢弃；退化面保留，兼容非平面四边形和双面模型。
            return nx*dx+ny*dy+nz*dz>=0||mx*dx+my*dy+mz*dz>=0;
        }
    }
}
