package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.util.IIcon;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL20;
import java.nio.FloatBuffer;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** CPU外观指令由本仓回放；不进入原版RenderBlocks/TESR/Entity或Tessellator生命周期。 */
public final class PreviewBackend {
    private final Set<String> full=new HashSet<>(Arrays.asList(VanillaContracts.FULL_BLOCKS));
    private final club.heiqi.qz_architect.client.appearance.VanillaAppearance appearance=new club.heiqi.qz_architect.client.appearance.VanillaAppearance();
    private final StateScope state=new StateScope();
    private final List<DrawFace> commands=new ArrayList<>();
    private static final int[][] STEP={{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    private static final int[][] VERTICES={{0,0,1,1,0,1,1,0,0,0,0,0},{0,1,0,1,1,0,1,1,1,0,1,1},
        {1,0,0,1,1,0,0,1,0,0,0,0},{0,0,1,0,1,1,1,1,1,1,0,1},
        {0,0,0,0,1,0,0,1,1,0,0,1},{1,0,1,1,1,1,1,1,0,1,0,0}};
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
        /** 仅落在格位边界的面可被明确完整不透明邻体遮蔽，盒体缩进面不受影响。 */
        private boolean covered(PreviewPart.Cell cell,double[] vertices){
            for(int axis=0;axis<3;axis++)for(int edge=0;edge<=1;edge++){
                boolean boundary=true;for(int i=0;i<4;i++)if(vertices[i*3+axis]!=edge)boundary=false;
                if(boundary){int dx=axis==0?(edge==0?-1:1):0,dy=axis==1?(edge==0?-1:1):0,dz=axis==2?(edge==0?-1:1):0;
                    if(opaque(part.neighbors.get(new PreviewPart.Key(cell.x+dx,cell.y+dy,cell.z+dz))))return true;
                }
            }return false;
        }
        private void shaped(PreviewPart.Cell cell,club.heiqi.qz_architect.client.appearance.VanillaAppearance.Model model){
            Block block=Block.getBlockFromName(model.texture);
            for(club.heiqi.qz_architect.client.appearance.VanillaAppearance.Box box:model.boxes)for(int side=0;side<6;side++){
                IIcon icon=block==null?null:block.getIcon(side,0);
                if(icon==null)reasons.put(cell.record.contract,"当前资源未提供简化外观材质");
                double[] vertices=box.face(side,model.facing);
                if(session.mode==PreviewSession.Mode.TERRAIN&&covered(cell,vertices))continue;
                for(int i=0;i<4;i++){vertices[i*3]+=cell.x;vertices[i*3+1]+=cell.y;vertices[i*3+2]+=cell.z;}
                float[] uv=icon==null?null:new float[]{icon.getMinU(),icon.getMaxV(),icon.getMinU(),icon.getMinV(),icon.getMaxU(),icon.getMinV(),icon.getMaxU(),icon.getMaxV()};
                faces.add(new Face(vertices,uv,icon==null));
            }
        }
        private void entity(PreviewPart.EntityMark entity){
            String key=entity.droppedItem?(entity.item==null?"item-unknown":"minecraft:item"):"entity-unknown";
            reasons.put(key,club.heiqi.qz_architect.client.appearance.EntityAppearance.reason(entity));
            // 小盒为有理由的纯外观标记，避免以不存在的图集材质冒充原版物品模型。
            for(int side=0;side<12;side++)faces.add(new Face(club.heiqi.qz_architect.client.appearance.EntityAppearance.face(entity,side),null,true));
        }
        private void cell(PreviewPart.Cell cell){
            ContentRecord record=cell.record;
            if("minecraft:air".equals(record.contract))return;
            if(session.mode==PreviewSession.Mode.BLOCKS && session.completed.contains(new PreviewPart.Key(cell.x,cell.y,cell.z)))return;
            club.heiqi.qz_architect.client.appearance.VanillaAppearance.Model model=appearance.model(record);
            if(model!=null) {
                if(model.reason!=null)reasons.put(record.contract,model.reason);
                if(!model.boxes.isEmpty()) { shaped(cell,model);return; }
            }
            boolean known=record.ref.partition.equals(ContentRecord.ENTRY)&&full.contains(record.contract);
            Block block=known?Block.getBlockFromName(record.contract):null;
            if(block==null)known=false;
            if(!known&&model==null)reasons.put(record.contract,"尚无该契约的外观解释");
            for(int side=0;side<6;side++){
                int[] d=STEP[side];ContentRecord neighbor=part.neighbors.get(new PreviewPart.Key(cell.x+d[0],cell.y+d[1],cell.z+d[2]));
                // 只有明确支持的不透明完整体覆盖面；未知内容/玻璃不能冒充遮蔽体。
                if(session.mode==PreviewSession.Mode.TERRAIN&&known&&opaque(neighbor))continue;
                IIcon icon=known?block.getIcon(side,0):null;
                if(known&&icon==null)reasons.put(record.contract,"当前资源未提供面材质");
                double[] vertices=new double[12];for(int i=0;i<4;i++){
                    vertices[i*3]=cell.x+VERTICES[side][i*3];vertices[i*3+1]=cell.y+VERTICES[side][i*3+1];vertices[i*3+2]=cell.z+VERTICES[side][i*3+2];}
                float[] uv=icon==null?null:new float[]{icon.getMinU(),icon.getMaxV(),icon.getMinU(),icon.getMinV(),icon.getMaxU(),icon.getMinV(),icon.getMaxU(),icon.getMaxV()};
                faces.add(new Face(vertices,uv,icon==null));
            }
        }
    }
    private boolean opaque(ContentRecord record){return record!=null&&record.ref.partition.equals(ContentRecord.ENTRY)
        &&full.contains(record.contract)&&!record.contract.equals("minecraft:air")&&!record.contract.equals("minecraft:glass");}
    public void render(Collection<PreviewSession> sessions,double cx,double cy,double cz){
        commands.clear();
        try{
        for(PreviewSession s:sessions)if(s.active&&s.transform!=null&&s.opacity>0){
            for(Mesh mesh:s.meshes.values()){
                mesh.world(s.transform);
                for(DrawFace draw:mesh.worldFaces){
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
                GL11.glDisable(GL11.GL_LIGHTING);GL11.glDisable(GL11.GL_CULL_FACE);GL11.glDisable(GL11.GL_ALPHA_TEST);
                // 只取得平台注册纹理；几何绘制始终由自身backend执行。
                Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
                boolean begun=false,placeholder=false;
                try{
                    for(DrawFace draw:commands){
                        if(!begun||placeholder!=draw.face.placeholder){
                            if(begun){GL11.glEnd();begun=false;}
                            placeholder=draw.face.placeholder;
                            if(placeholder)GL11.glDisable(GL11.GL_TEXTURE_2D);else GL11.glEnable(GL11.GL_TEXTURE_2D);
                            GL11.glBegin(GL11.GL_QUADS);begun=true;
                        }
                        if(placeholder)GL11.glColor4f(1,.15f,.7f,draw.alpha);else GL11.glColor4f(1,1,1,draw.alpha);
                        for(int i=0;i<4;i++){
                            if(!placeholder)GL11.glTexCoord2f(draw.face.uv[i*2],draw.face.uv[i*2+1]);
                            GL11.glVertex3d(draw.vertices[i*3]-cx,draw.vertices[i*3+1]-cy,draw.vertices[i*3+2]-cz);
                        }
                    }
                }finally{if(begun)GL11.glEnd();}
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
    /** 选区也是纯外观命令，只绘制12条边，不进入原版选框渲染。 */
    public void selection(long[] first,long[] second,double cx,double cy,double cz){
        if(first==null)return;
        state.run(()->{
            GL11.glDisable(GL11.GL_TEXTURE_2D);GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthMask(false);
            GL11.glColor4f(230/255f,184/255f,125/255f,1);box(first,first,cx,cy,cz);
            if(second!=null){
                GL11.glColor4f(143/255f,201/255f,229/255f,1);box(second,second,cx,cy,cz);
                GL11.glColor4f(200/255f,225/255f,165/255f,1);box(first,second,cx,cy,cz);
            }
        });
    }
    private static void box(long[] first,long[] second,double cx,double cy,double cz){
        double[] min=new double[3],max=new double[3],camera={cx,cy,cz};
        for(int a=0;a<3;a++){min[a]=(double)Math.min(first[a],second[a])-camera[a];max[a]=(double)Math.max(first[a],second[a])+1-camera[a];}
        GL11.glBegin(GL11.GL_LINES);try{
            for(int axis=0;axis<3;axis++)for(int bits=0;bits<4;bits++)for(int end=0;end<2;end++){
                double[] p=new double[3];int bit=0;
                for(int a=0;a<3;a++)p[a]=a==axis?(end==0?min[a]:max[a]):(((bits>>bit++)&1)==0?min[a]:max[a]);
                GL11.glVertex3d(p[0],p[1],p[2]);
            }
        }finally{GL11.glEnd();}
    }
    /** 只保护本后端触碰的固定管线状态；查询和恢复都经宿主转换的 LWJGL 入口。 */
    private static final class StateScope {
        private final FloatBuffer color=BufferUtils.createFloatBuffer(16),coordinates=BufferUtils.createFloatBuffer(16);
        void run(Runnable draw){
            int matrix=GL11.glGetInteger(GL11.GL_MATRIX_MODE),unit=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int depthFunction=GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
            int eqRgb=GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB),eqAlpha=GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
            int srcRgb=GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB),dstRgb=GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
            int srcAlpha=GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA),dstAlpha=GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
            boolean depth=GL11.glIsEnabled(GL11.GL_DEPTH_TEST),depthWrite=GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
            boolean blend=GL11.glIsEnabled(GL11.GL_BLEND),lighting=GL11.glIsEnabled(GL11.GL_LIGHTING),cull=GL11.glIsEnabled(GL11.GL_CULL_FACE),alpha=GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
            color.clear();GL11.glGetFloat(GL11.GL_CURRENT_COLOR,color);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            int texture=GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);boolean textured=GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
            coordinates.clear();GL11.glGetFloat(GL11.GL_CURRENT_TEXTURE_COORDS,coordinates);
            try{draw.run();}finally{
                GL13.glActiveTexture(GL13.GL_TEXTURE0);GL11.glBindTexture(GL11.GL_TEXTURE_2D,texture);enable(GL11.GL_TEXTURE_2D,textured);
                GL11.glTexCoord4f(coordinates.get(0),coordinates.get(1),coordinates.get(2),coordinates.get(3));
                GL13.glActiveTexture(unit);GL20.glBlendEquationSeparate(eqRgb,eqAlpha);GL14.glBlendFuncSeparate(srcRgb,dstRgb,srcAlpha,dstAlpha);
                enable(GL11.GL_DEPTH_TEST,depth);GL11.glDepthFunc(depthFunction);GL11.glDepthMask(depthWrite);
                enable(GL11.GL_BLEND,blend);enable(GL11.GL_LIGHTING,lighting);enable(GL11.GL_CULL_FACE,cull);enable(GL11.GL_ALPHA_TEST,alpha);
                GL11.glColor4f(color.get(0),color.get(1),color.get(2),color.get(3));GL11.glMatrixMode(matrix);
            }
        }
        private static void enable(int capability,boolean enabled){if(enabled)GL11.glEnable(capability);else GL11.glDisable(capability);}
    }
    public static final class Mesh {
        final List<Face> faces;public final Map<String,String> reasons;
        private SpatialTransform worldTransform;
        private final List<DrawFace> worldFaces=new ArrayList<>();
        Mesh(List<Face> faces,Map<String,String> reasons){this.faces=faces;this.reasons=Collections.unmodifiableMap(reasons);}
        void world(SpatialTransform transform){
            if(worldTransform==transform)return;
            if(worldFaces.isEmpty())for(Face face:faces)worldFaces.add(new DrawFace(face));
            for(DrawFace draw:worldFaces){double x=0,y=0,z=0;
                for(int i=0;i<4;i++){double[] p=transform.point(draw.face.vertices[i*3],draw.face.vertices[i*3+1],draw.face.vertices[i*3+2]);
                    draw.vertices[i*3]=p[0];draw.vertices[i*3+1]=p[1];draw.vertices[i*3+2]=p[2];x+=p[0];y+=p[1];z+=p[2];}
                draw.cx=x*.25;draw.cy=y*.25;draw.cz=z*.25;
            }
            worldTransform=transform;
        }
    }
    private static final class Face {
        final double[] vertices;final float[] uv;final boolean placeholder;
        Face(double[] vertices,float[] uv,boolean placeholder){this.vertices=vertices;this.uv=uv;this.placeholder=placeholder;}
    }
    private static final class DrawFace {
        final double[] vertices=new double[12];final Face face;
        float alpha;double distance,cx,cy,cz;
        DrawFace(Face face){this.face=face;}
    }
}
