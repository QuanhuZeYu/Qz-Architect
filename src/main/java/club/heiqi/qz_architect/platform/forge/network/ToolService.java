package club.heiqi.qz_architect.platform.forge.network;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 正式工具业务接缝。捕获/活动进度在宿主线程，目录校验在现有共享worker；无命令或历史存储。 */
public final class ToolService {
    private final ServerRuntime runtime;
    private final Path cards;
    private final Executor executor;
    private final Consumer<Runnable> mailbox;
    private final Map<EntityPlayerMP,Object> listing=new IdentityHashMap<>();
    private boolean closed;
    public ToolService(ServerRuntime runtime,Path cards,Executor executor,Consumer<Runnable> mailbox){this.runtime=runtime;this.cards=cards;this.executor=executor;this.mailbox=mailbox;}
    public boolean ready(){return !closed&&runtime.instances().ready();}
    public void disconnected(EntityPlayerMP player){listing.remove(player);}
    public void close(){closed=true;listing.clear();}
    public void receive(ToolMessage request,EntityPlayerMP player,Consumer<ToolMessage> reply){
        if(!ready())throw new IllegalStateException("服务端工具正在准备");
        switch(request.kind){
            case AUTHORITY:
                ToolMessage authority=response(request,ToolMessage.Kind.AUTHORITY_REPLY);authority.administrator=player.canCommandSenderUseCommand(2,"qz_tools");authority.creative=player.capabilities.isCreativeMode;reply.accept(authority);return;
            case CAPTURE:
                WorldServer world=(WorldServer)player.worldObj;validateBounds(request,world.getHeight());
                String name=request.name.trim();if(name.isEmpty())name=new SimpleDateFormat("yyyy-MM-dd-HH-mm").format(new Date());
                CaptureRequest capture=new CaptureRequest(player.getUniqueID(),"dimension:"+world.provider.dimensionId,name,request.x1,request.y1,request.z1,request.x2,request.y2,request.z2);
                try{runtime.capture(world,capture);}catch(IOException e){throw new IllegalStateException("捕获接管失败："+e.getMessage(),e);}
                ToolMessage accepted=response(request,ToolMessage.Kind.CAPTURED);accepted.capture=capture.id;accepted.name=name;reply.accept(accepted);return;
            case PROGRESS:
                List<CaptureJob> jobs=runtime.activeCaptures();jobs.sort(Comparator.comparing(job->job.request.id.toString()));
                ToolMessage progress=response(request,ToolMessage.Kind.PROGRESS_PAGE);List<ToolMessage.ProgressRow> rows=new ArrayList<>();
                for(CaptureJob job:jobs){if(request.mine&&!job.request.owner.equals(player.getUniqueID()))continue;
                    if(request.cursor!=null&&job.request.id.toString().compareTo(request.cursor.toString())<=0)continue;
                    if(rows.size()==ToolMessage.MAX_ROWS){progress.more=true;break;}
                    CaptureRequest facts=job.request;rows.add(new ToolMessage.ProgressRow(facts.id,facts.owner,ToolMessage.bounded(facts.name,ToolMessage.MAX_NAME),facts.world,job.state(),ToolMessage.bounded(job.status(),1024),facts.sizeX(),facts.sizeY(),facts.sizeZ()));progress.cursor=facts.id;
                }
                progress.progress=rows;reply.accept(progress);return;
            case LIBRARY:
                if(listing.containsKey(player))throw new IllegalStateException("蓝图库正在读取，请等待当前页");
                if(listing.size()>=128)throw new IllegalStateException("蓝图库查询已满");Object listingToken=new Object();listing.put(player,listingToken);
                final long pageAccepted=System.nanoTime();
                try{executor.execute(()->{
                    final long pageStarted=System.nanoTime();ToolMessage result;
                    try{result=libraryPage(cards,request);}catch(IOException|RuntimeException e){ServerRuntime.LOG.error("工具蓝图库页读取失败",e);result=failure(request,"蓝图库读取失败："+e.getMessage());}
                    ToolMessage page=result;ServerRuntime.LOG.info("tool.library_page request={} outcome={} rows={} queueMs={} readMs={}",request.request,page.kind,page.library.size(),(pageStarted-pageAccepted)/1000000,(System.nanoTime()-pageStarted)/1000000);mailbox.accept(()->{if(closed||listing.get(player)!=listingToken)return;listing.remove(player);reply.accept(page);});
                });}catch(java.util.concurrent.RejectedExecutionException e){listing.remove(player);throw new IllegalStateException("蓝图库后台队列已满",e);}return;
            case LIBRARY_STATUS:
                final BlueprintIdentity queried=java.util.Objects.requireNonNull(request.identity,"查询缺少蓝图身份");
                try{executor.execute(()->{
                    ToolMessage result;try{synchronized(runtime.library()){
                        Path target=cards.resolve(queried.id+".png");result=response(request,ToolMessage.Kind.STATUS_REPLY);result.identity=queried;
                        cardStatus(target,queried,result);
                    }}catch(IOException|RuntimeException error){result=failure(request,"蓝图状态查询失败，请重试查询");ServerRuntime.LOG.warn("tool.library_status_failed request="+request.request+" card="+queried.id,error);}
                    ToolMessage outcome=result;mailbox.accept(()->{if(!closed)reply.accept(outcome);});
                });}catch(java.util.concurrent.RejectedExecutionException error){throw new IllegalStateException("蓝图库文件工作队列已满",error);}return;
            case LIBRARY_DELETE:
                ToolMessage.validateRenameName(request.name);final BlueprintIdentity deleting=java.util.Objects.requireNonNull(request.identity,"删除缺少蓝图身份");final String confirmedName=request.name;
                final UUID deleteActor=player.getUniqueID();final boolean deleteOperator=player.canCommandSenderUseCommand(2,"qz_tools");final long deleteStarted=System.nanoTime();
                ServerRuntime.LOG.info("tool.delete_accept request={} card={} actor={} op={}",request.request,deleting.id,deleteActor,deleteOperator);
                try{executor.execute(()->{
                    ToolMessage result;try{synchronized(runtime.library()){
                        Path target=cards.resolve(deleting.id+".png");
                        deleteCard(target,deleting,confirmedName,deleteActor,deleteOperator);result=response(request,ToolMessage.Kind.DELETED);result.identity=deleting;result.name=confirmedName;
                    }}catch(IOException|RuntimeException error){result=failure(request,error instanceof java.nio.file.AccessDeniedException?"文件正在使用或无法删除；结束相关预览、建造或传输后再试":"蓝图删除失败："+error.getMessage());ServerRuntime.LOG.warn("tool.delete_failed request="+request.request+" card="+deleting.id,error);}
                    ToolMessage outcome=result;ServerRuntime.LOG.info("tool.delete_result request={} card={} actor={} op={} outcome={} elapsedMs={}",request.request,deleting.id,deleteActor,deleteOperator,outcome.kind,(System.nanoTime()-deleteStarted)/1000000);
                    mailbox.accept(()->{
                        if(closed||!runtime.instances().ready())return;
                        if(outcome.kind==ToolMessage.Kind.DELETED){try{runtime.libraryDeleted(deleting);}catch(RuntimeException notification){ServerRuntime.LOG.error("tool.delete_notification_failed request="+request.request+" card="+deleting.id,notification);outcome.error="服务端文件已删除；引用实例通知未确认，请查询当前事实";}}
                        reply.accept(outcome);
                    });
                });}catch(java.util.concurrent.RejectedExecutionException error){throw new IllegalStateException("蓝图库文件工作队列已满",error);}return;
            case LIBRARY_RENAME:
                ToolMessage.validateRenameName(request.name);final BlueprintIdentity expected=java.util.Objects.requireNonNull(request.identity,"改名缺少蓝图身份");final String newName=request.name;
                // 受理时冻结执行者与OP资格；已受理的文件修改不因离线撤回，worker不访问玩家或世界。
                final UUID actor=player.getUniqueID();final boolean operator=player.canCommandSenderUseCommand(2,"qz_tools");final long started=System.nanoTime();
                ServerRuntime.LOG.info("tool.rename_accept request={} card={} actor={} op={}",request.request,expected.id,actor,operator);
                try{executor.execute(()->{
                    ToolMessage outcome;try{
                        Path target=cards.resolve(expected.id+".png");try(PngCardReader card=new PngCardReader(target)){if(!expected.equals(card.identity()))throw new IOException("蓝图身份已变化，请刷新");if(!operator&&!actor.equals(card.owner()))throw new IOException("仅服务端蓝图所有者或管理员/OP可改名");}
                        BlueprintIdentity renamed=club.heiqi.qz_architect.storage.png.PngCardRewriter.rename(target,expected,newName);
                        outcome=response(request,ToolMessage.Kind.RENAMED);outcome.identity=renamed;outcome.name=newName;
                    }catch(IOException|RuntimeException error){ServerRuntime.LOG.error("tool.rename_failed request="+request.request+" card="+expected.id,error);outcome=failure(request,error instanceof java.nio.file.AccessDeniedException?"文件正在使用或无法替换；结束相关预览、建造或传输后再试":"蓝图改名失败："+error.getMessage());}
                    ToolMessage result=outcome;ServerRuntime.LOG.info("tool.rename_result request={} card={} actor={} op={} outcome={} elapsedMs={}",request.request,expected.id,actor,operator,result.kind,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));mailbox.accept(()->{if(!closed)reply.accept(result);});
                });}catch(java.util.concurrent.RejectedExecutionException error){throw new IllegalStateException("蓝图库文件工作队列已满",error);}return;
            case PICK:
                List<InstanceFacts> facts=new ArrayList<>();for(InstanceDirectory.Entry entry:runtime.instances().directory()){
                    InstanceDirectory.Detail detail=runtime.instances().detail(entry.id);if(detail!=null)facts.add(detail.facts);
                }
                ToolMessage picked=response(request,ToolMessage.Kind.PICKED);
                double reach=Math.min(request.reach,player.theItemInWorldManager.getBlockReachDistance());
                picked.picked=club.heiqi.qz_architect.core.space.WorldInteraction.pick(facts,player.dimension,request.eye,request.look,reach,request.blockDistance);
                reply.accept(picked);return;
            default:throw new IllegalArgumentException("客户端工具操作无效");
        }
    }
    public static void validateBounds(ToolMessage request,int height){
        if(request.x1<-29999999L||request.x1>29999999L||request.x2<-29999999L||request.x2>29999999L
            ||request.z1<-29999999L||request.z1>29999999L||request.z2<-29999999L||request.z2>29999999L
            ||request.y1<0||request.y1>=height||request.y2<0||request.y2>=height)throw new IllegalArgumentException("选区超出当前世界坐标范围");
    }
    /** UUID游标实时页，无全库缓存；最多33文件名和每页32张校验，不将本体读入内存。 */
    public static ToolMessage libraryPage(Path cards,ToolMessage request)throws IOException{
        Comparator<Path> order=Comparator.comparing(path->path.getFileName().toString());PriorityQueue<Path> selected=new PriorityQueue<>(33,order.reversed());
        String cursor=request.cursor==null?"":request.cursor.toString();boolean overflow=false;
        try(DirectoryStream<Path> files=Files.newDirectoryStream(cards,"*.png")){
            for(Path file:files){String filename=file.getFileName().toString();if(filename.startsWith("."))continue;String id=filename.substring(0,filename.length()-4);
                try{UUID.fromString(id);}catch(IllegalArgumentException e){throw new IOException("正式卡片文件名不是UUID："+filename,e);}
                if(id.compareTo(cursor)<=0)continue;selected.add(file);if(selected.size()>33){selected.poll();overflow=true;}
            }
        }
        List<Path> files=new ArrayList<>(selected);files.sort(order);ToolMessage page=response(request,ToolMessage.Kind.LIBRARY_PAGE);
        List<ToolMessage.LibraryRow> rows=new ArrayList<>();String query=request.name.toLowerCase(Locale.ROOT);int processed=0;
        for(Path file:files){if(processed>=32||rows.size()>=ToolMessage.MAX_ROWS)break;
            PngCardReader.Summary card=PngCardReader.summary(file);
            if(!file.getFileName().toString().equals(card.identity.id+".png"))throw new IOException("正式卡片文件名与身份不符");
            if(card.name.toLowerCase(Locale.ROOT).contains(query))rows.add(new ToolMessage.LibraryRow(card.identity,card.owner,ToolMessage.bounded(card.name,ToolMessage.MAX_NAME),card.sizeX,card.sizeY,card.sizeZ,card.bodyLength));
            processed++;page.cursor=card.identity.id;
        }
        page.library=rows;page.more=overflow||processed<files.size();return page;
    }
    /** 文件锁由受管库调用方持有；关闭自身读取句柄后才删除，失败不先停止引用实例。 */
    public static void deleteCard(Path target,BlueprintIdentity expected,String confirmedName,UUID actor,boolean operator)throws IOException{
        ToolMessage.validateRenameName(confirmedName);managedCard(target,expected);
        try(PngCardReader card=new PngCardReader(target)){
            if(!expected.equals(card.identity())||!confirmedName.equals(card.name()))throw new IOException("蓝图身份或名称已变化，请刷新后重新确认删除");
            if(!operator&&!actor.equals(card.owner()))throw new IOException("仅服务端蓝图所有者或管理员/OP可删除");
        }
        Files.delete(target);
    }
    /** 精确UUID缺失才表示不存在；摘要损坏、无法打开及权限错误均向上传递，不能伪装缺失。 */
    public static void cardStatus(Path target,BlueprintIdentity expected,ToolMessage result)throws IOException{
        managedCard(target,expected);result.identity=expected;result.present=false;result.currentIdentity=null;
        try{PngCardReader.Summary card=PngCardReader.summary(target);result.present=true;result.currentIdentity=card.identity;result.name=card.name;}
        catch(java.nio.file.NoSuchFileException missing){return;}
        catch(java.io.FileNotFoundException missing){try{Files.readAttributes(target,java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);}catch(java.nio.file.NoSuchFileException absent){return;}throw missing;}
        if(!result.currentIdentity.id.equals(expected.id))throw new IOException("正式卡片文件名与身份不符");
    }
    private static void managedCard(Path target,BlueprintIdentity expected)throws IOException{
        if(expected==null||!target.getFileName().toString().equals(expected.id+".png")||Files.isSymbolicLink(target))throw new IOException("只能操作受管UUID卡片");
    }
    public static ToolMessage response(ToolMessage request,ToolMessage.Kind kind){return new ToolMessage(kind,request.epoch,request.request);}
    public static ToolMessage failure(ToolMessage request,String reason){ToolMessage result=response(request,ToolMessage.Kind.FAILURE);result.error=ToolMessage.bounded(reason,1024);return result;}
}
