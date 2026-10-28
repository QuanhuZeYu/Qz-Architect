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
    private final List<Mesh> commands=new ArrayList<>(),drawCommands=new ArrayList<>();
    private final PreviewVertexBatch batch=new PreviewVertexBatch();
    private static final int[][] VERTICES={{0,0,0,1,0,0,1,0,1,0,0,1},
        {0,1,1,1,1,1,1,1,0,0,1,0},
        {0,0,0,0,1,0,1,1,0,1,0,0},
        {1,0,1,1,1,1,0,1,1,0,0,1},
        {0,0,1,0,1,1,0,1,0,0,0,0},
        {1,0,0,1,1,0,1,1,1,1,0,1}};
    public PreviewBackend(){
        club.heiqi.qz_architect.client.appearance.MalisisDoorsAppearance.install(appearance);
    }
    Builder begin(PreviewOrientation part,PreviewSession session){return new Builder(part,session);}
    /** 客户端每 cell、占位格或合并矩形让出；单 cell 材质解析不可抢占，预算是协作式截止。 */
    public final class Builder {
        private final PreviewPart part;
        private final PreviewOrientation orientation;
        private final PreviewSession session;
        private final boolean terrain;
        private final List<Face> faces=new ArrayList<>();
        // 几何合并不能丢掉内部占位格；交互拾取仍按全部实际格位判断，不从代表面反推。
        private final java.util.Set<PreviewPart.Key> cells=new java.util.LinkedHashSet<>();
        private PreviewPlaceholderMesh placeholders;
        private final Map<PreviewPart.Key,Boolean> opaque=new java.util.HashMap<>();
        private final PreviewFaceOcclusion occlusion=new PreviewFaceOcclusion(opaque);
        private java.util.Iterator<Map.Entry<PreviewPart.Key,club.heiqi.qz_architect.core.content.ContentRecord>> halo;
        private final Map<String,String> reasons=new LinkedHashMap<>();
        private int cursor,entityCursor;
        private PreviewSection section;
        private boolean ready;
        private Builder(PreviewOrientation part,PreviewSession session){
            this.orientation=part;this.part=part.source;this.session=session;terrain=session.mode==PreviewSession.Mode.TERRAIN;
        }
        public boolean advance(long deadlineNanos){
            if(ready)return true;
            while(cursor<part.cells.size()){
                if(System.nanoTime()>=deadlineNanos)return false;
                cell(part.cells.get(cursor++));
            }
            while(entityCursor<part.entities.size()){
                if(System.nanoTime()>=deadlineNanos)return false;
                entity(part.entities.get(entityCursor++));
            }
            // 邻域也经过实际外观解释；未知内容成为占位后，跨分区边界同样提供遮挡。
            if(halo==null)halo=part.neighbors.entrySet().iterator();
            while(halo.hasNext()){
                if(System.nanoTime()>=deadlineNanos)return false;
                Map.Entry<PreviewPart.Key,club.heiqi.qz_architect.core.content.ContentRecord> entry=halo.next();
                PreviewPart.Key key=entry.getKey();
                if(!opaque.containsKey(key)&&adjacent(key))model(new PreviewPart.Cell(key.x,key.y,key.z,entry.getValue()));
            }
            if(placeholders!=null){
                if(!placeholders.advance(faces,occlusion,deadlineNanos))return false;
                placeholders=null;
            }
            if(section==null){if(System.nanoTime()>=deadlineNanos)return false;section=new PreviewSection(part.key,faces,occlusion);}
            ready=section.build(deadlineNanos);return ready;
        }
        public Mesh finish(){
            if(!ready)throw new IllegalStateException("局部外观尚未完成");
            if(part.entityReason!=null)reasons.put("entity-limit",part.entityReason);
            return new Mesh(faces,reasons,section,cells);
        }
        /** 只解释与本分区共面的第一层邻格；更外层资料仅供模型查询，不推导其遮挡。 */
        private boolean adjacent(PreviewPart.Key key){
            long x=key.x-part.key.x*PreviewPart.EDGE,y=key.y-part.key.y*PreviewPart.EDGE,z=key.z-part.key.z*PreviewPart.EDGE;
            int edge=PreviewPart.EDGE;
            if(x< -1||x>edge||y< -1||y>edge||z< -1||z>edge)return false;
            return (x<0||x>=edge?1:0)+(y<0||y>=edge?1:0)+(z<0||z>=edge?1:0)==1;
        }
        private void entity(PreviewPart.EntityMark entity){
            String key=entity.droppedItem?(entity.item==null?"item-unknown":"minecraft:item"):"entity-unknown";
            reasons.put(key,club.heiqi.qz_architect.client.appearance.EntityAppearance.reason(entity));
            // 小盒为有理由的纯外观标记，避免以不存在的图集材质冒充原版物品模型。
            for(int side=0;side<12;side++){
                double[] vertices=club.heiqi.qz_architect.client.appearance.EntityAppearance.face(entity,side);
                orientation.sourceEntityVertex(vertices,entity.x,entity.y,entity.z);
                faces.add(new Face(vertices,null,true,null,entity.id));
            }
        }
        private club.heiqi.qz_architect.client.appearance.AppearanceMesh model(PreviewPart.Cell cell){
            PreviewPart.Key key=new PreviewPart.Key(cell.x,cell.y,cell.z);
            PreviewPart.Cell target=orientation.cell(cell);
            String problem=orientation.target.appearanceProblems.get(new PreviewPart.Key(target.x,target.y,target.z));
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model=null;
            if(problem==null)try{
                model=appearance.compile(orientation.target,target,terrain);
            }catch(RuntimeException|LinkageError error){
                // 外观提供者失败必须暴露上下文，同时隔离单格，不能停止整个蓝图。
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error(
                    "预览单格外观失败 session="+session.id+" cell="+key+" contract="+cell.record.contract,error);
                problem="单格外观解释失败，详情见日志";
            }
            opaque.put(key,model==null||appearance.opaque(target.record));
            if(model==null)reasons.put(cell.record.contract,problem==null?"尚无该内容状态的外观解释":problem);
            return model;
        }
        private void cell(PreviewPart.Cell cell){
            PreviewPart.Key key=new PreviewPart.Key(cell.x,cell.y,cell.z);
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model=model(cell);
            if(model==null){
                cells.add(key);
                if(terrain){
                    if(placeholders==null)placeholders=new PreviewPlaceholderMesh(part.key,VERTICES);
                    placeholders.add(key);return;
                }
                // BLOCKS 保留逐格六面，完成过滤后才能正确显露相邻格的洞壁。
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
            if(model.getVertexCount()>0)cells.add(key);
            for(int first=0;first<model.getVertexCount();first+=4){
                double[] vertices=new double[12];float[] uv=new float[8],colors=new float[16];
                for(int i=0;i<4;i++){
                    int vertex=first+(orientation.reflected?3-i:i);
                    orientation.sourceVertex(vertices,i,cell.x,cell.y,cell.z,model.get(vertex,0),model.get(vertex,1),model.get(vertex,2));
                    uv[i*2]=model.get(vertex,3);uv[i*2+1]=model.get(vertex,4);
                    for(int c=0;c<4;c++)colors[i*4+c]=model.get(vertex,5+c);
                }
                faces.add(new Face(vertices,uv,colors,key,null));
            }
        }
    }
    private final long scanEpoch=System.nanoTime();
    private final PreviewFrustum frustum=new PreviewFrustum();
    private final Runnable sceneDraw=this::drawScene,sectionDraw=this::drawSections;
    private Collection<PreviewSession> renderingSessions;
    private double cameraX,cameraY,cameraZ;
    private long preparationDeadline,renderNanos,maxRenderNanos,candidateFaces,submittedFaces;
    private int drawCalls,prepareCursor,totalSections,culledSections;
    public String inspect(){return "分区draw="+drawCalls+"，可见分区="+(totalSections-culledSections)+"/"+totalSections
        +"，视锥剔除="+culledSections+"，视锥内候选面="+candidateFaces+"，提交面="+submittedFaces+"，本帧绘制ns="+renderNanos+"，最长绘制ns="+maxRenderNanos;}
    void close(){batch.close();}
    public void render(Collection<PreviewSession> sessions,double cx,double cy,double cz,long budgetNanos){
        long start=System.nanoTime(),deadline=start+budgetNanos;drawCalls=totalSections=culledSections=0;candidateFaces=submittedFaces=0;
        renderingSessions=sessions;cameraX=cx;cameraY=cy;cameraZ=cz;commands.clear();
        try{
            double scanPhase=((start-scanEpoch)%4_000_000_000L)/4_000_000_000.0;
            frustum.capture();
            for(PreviewSession s:sessions)if(s.active&&s.transform!=null&&s.opacity>0){
                s.syncOrientation();
                s.bounds.update(s.transform,s.sx,s.sy,s.sz);
                s.scanPosition=s.bounds.scanPosition(s.construction.axis.ordinal(),s.construction.reverse,scanPhase);
                for(Mesh mesh:s.meshes.values()){
                    totalSections++;mesh.section.prepare(s,cx,cy,cz);
                    // 不可见分区不排序、不上传、不提交GPU，转回视野时继续原有有界推进。
                    if(!mesh.section.visible(frustum,cx,cy,cz)){culledSections++;continue;}
                    candidateFaces+=mesh.section.faceCount();commands.add(mesh);
                }
            }
            preparationDeadline=deadline;
            for(int index=0;index<commands.size();index++)drawCommands.add(commands.get(index));
            sortCommands();state.run(sceneDraw);
        }finally{
            renderingSessions=null;commands.clear();drawCommands.clear();renderNanos=System.nanoTime()-start;maxRenderNanos=Math.max(maxRenderNanos,renderNanos);
        }
    }
    /** 原地最小堆输出远到近顺序，避免每帧TimSort临时数组。 */
    private void sortCommands(){
        int size=drawCommands.size();for(int i=size/2-1;i>=0;i--)siftCommands(i,size);
        for(int end=size-1;end>0;end--){Mesh first=drawCommands.get(0);drawCommands.set(0,drawCommands.get(end));drawCommands.set(end,first);siftCommands(0,end);}
    }
    private void siftCommands(int root,int size){
        Mesh value=drawCommands.get(root);
        while(root<size/2){
            int child=root*2+1;
            if(child+1<size&&drawCommands.get(child+1).section.distance<drawCommands.get(child).section.distance)child++;
            if(value.section.distance<=drawCommands.get(child).section.distance)break;
            drawCommands.set(root,drawCommands.get(child));root=child;
        }
        drawCommands.set(root,value);
    }
    private void drawScene(){
        GL11.glMatrixMode(GL11.GL_MODELVIEW);GL11.glPushMatrix();
        try{
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthFunc(GL11.GL_LEQUAL);GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_LIGHTING);GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);GL11.glFrontFace(GL11.GL_CCW);
            GL11.glEnable(GL11.GL_ALPHA_TEST);GL11.glAlphaFunc(GL11.GL_GREATER,0);
            Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
            // 投影共面偏移只影响片元深度，保持世界遮挡。
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);GL11.glPolygonOffset(-1f,-1f);
            if(!commands.isEmpty())batch.run(sectionDraw);
            GL20.glUseProgram(0);GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);GL11.glDisable(GL11.GL_TEXTURE_2D);
            for(PreviewSession s:renderingSessions)if(s.active&&s.transform!=null&&s.opacity>0){
                s.bounds.overlay.camera(cameraX,cameraY,cameraZ,Math.max(1f,Minecraft.getMinecraft().displayHeight/720f));
                s.bounds.overlay.run();
            }
        }finally{GL11.glPopMatrix();}
    }
    /** 排序与上传共享同一软截止时间，已开始的单次 GL 上传允许自然完成。 */
    private void prepareSections(long deadline){
        // 每个分区先提交上轮结果再排序；轮转游标让昂贵分区耗尽预算后仍能继续其它分区。
        for(int count=0;count<commands.size()&&System.nanoTime()<deadline;count++){
            if(prepareCursor>=commands.size())prepareCursor=0;
            PreviewSection section=commands.get(prepareCursor++).section;
            section.upload(deadline);section.advanceOrder(deadline);section.upload(deadline);
        }
    }
    private void drawSections(){
        // 上传和绘制共用 batch 的 GL 绑定保存/恢复作用域。
        prepareSections(preparationDeadline);
        for(Mesh mesh:drawCommands)if(batch.draw(mesh.section)){drawCalls++;submittedFaces+=mesh.section.submittedFaceCount();}
    }
    private final CaptureSelectionRenderer captureSelection=new CaptureSelectionRenderer();
    /** 准备阶段仅更新 CPU 几何，UI/tick 不触发 GL。 */
    void prepareSelection(ToolController.Selection selection,club.heiqi.qz_architect.core.capture.CaptureProgress progress,
        double cx,double cy,double cz,int distance){captureSelection.prepare(selection,progress,cx,cy,cz,distance);}
    void clearSelection(){captureSelection.clear();}
    /** 几何批次由自身 backend 回放，并沿用预览的完整状态隔离。 */
    public void selection(double cx,double cy,double cz){
        if(!captureSelection.prepared())return;
        captureSelection.camera(cx,cy,cz,Math.max(1f,Minecraft.getMinecraft().displayHeight/720f));
        state.run(captureSelection);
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
        final java.util.Set<PreviewPart.Key> cells;
        final PreviewSection section;
        Mesh(List<Face> faces,Map<String,String> reasons,PreviewSection section,java.util.Set<PreviewPart.Key> cells){
            this.faces=faces;this.reasons=Collections.unmodifiableMap(reasons);
            this.section=section;this.cells=Collections.unmodifiableSet(cells);
        }
        void close(){section.close();}
    }
    static final class Face {
        final double[] vertices;final float[] uv,colors;final boolean placeholder;final PreviewPart.Key cell;final Long entity;
        Face(double[] vertices,float[] uv,boolean placeholder,PreviewPart.Key cell,Long entity){
            this.vertices=vertices;this.uv=uv;this.colors=null;this.placeholder=placeholder;this.cell=cell;this.entity=entity;
        }
        Face(double[] vertices,float[] uv,float[] colors,PreviewPart.Key cell,Long entity){
            this.vertices=vertices;this.uv=uv;this.colors=colors;this.placeholder=false;this.cell=cell;this.entity=entity;
        }
    }
}
