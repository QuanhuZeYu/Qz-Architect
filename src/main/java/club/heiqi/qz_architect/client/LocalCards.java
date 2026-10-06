package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.platform.forge.network.ToolMessage;
import club.heiqi.qz_architect.platform.forge.network.ToolService;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 客户端正式卡片库：只复用共享worker做文件工作，结果通过宿主邮箱交回。
 * 不持有世界或屏幕；调用者按自己的屏幕epoch丢弃过期结果。
 * 导入复制原PNG，保留封面及包装；只删除自己的临时文件，绝不删除用户来源。 */
public final class LocalCards {
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private final Path cards;
    private final Executor worker;
    private final Consumer<Runnable> mailbox;
    private final Object publication=new Object();
    public LocalCards(Path cards,Executor sharedWorker,Consumer<Runnable> hostMailbox){
        this.cards=Objects.requireNonNull(cards).toAbsolutePath().normalize();
        this.worker=Objects.requireNonNull(sharedWorker);this.mailbox=Objects.requireNonNull(hostMailbox);
    }
    public static final class Card {
        public final ToolMessage.LibraryRow row;public final Path path;
        private Card(ToolMessage.LibraryRow row,Path path){this.row=row;this.path=path;}
    }
    public static final class Page {
        public final List<Card> cards;public final UUID cursor;public final boolean more;
        private Page(List<Card> cards,UUID cursor,boolean more){
            this.cards=Collections.unmodifiableList(new ArrayList<>(cards));this.cursor=cursor;this.more=more;
        }
    }
    public void read(UUID cursor,String query,Consumer<Page> success,Consumer<String> fail){
        submit("查询",()->{
            Files.createDirectories(cards);
            ToolMessage request=new ToolMessage(ToolMessage.Kind.LIBRARY,UUID.randomUUID(),UUID.randomUUID());
            request.cursor=cursor;request.name=query==null?"":query;
            ToolMessage response=ToolService.libraryPage(cards,request);List<Card> result=new ArrayList<>();
            for(ToolMessage.LibraryRow row:response.library)result.add(new Card(row,cards.resolve(row.identity.id+".png")));
            return new Page(result,response.cursor,response.more);
        },success,fail);
    }
    public void importPng(Path source,Consumer<Card> success,Consumer<String> fail){
        submit("导入",()->{
            Files.createDirectories(cards);Path temp=Files.createTempFile(cards,".import-temp-",".png");
            try{
                Files.copy(source,temp,StandardCopyOption.REPLACE_EXISTING);
                BlueprintIdentity valid=CardValidator.validate(temp);Card imported=describe(temp,valid);
                Path target=cards.resolve(valid.id+".png");
                // 同一服务的并发发布串行检查身份；已存在的包装原样保留，不覆盖。
                synchronized(publication){
                    if(Files.exists(target)){
                        BlueprintIdentity existing=CardValidator.validate(target);
                        if(!valid.equals(existing))throw new IOException("同UUID已存在不同本体，无法导入");
                        return describe(target,existing);
                    }
                    Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE);
                    return new Card(imported.row,target);
                }
            }finally{Files.deleteIfExists(temp);}
        },success,fail);
    }
    public void rename(BlueprintIdentity identity,String name,Consumer<Card> success,Consumer<String> fail){
        Objects.requireNonNull(identity);ToolMessage.validateRenameName(name);
        submit("改名",()->{synchronized(publication){Path target=cards.resolve(identity.id+".png");BlueprintIdentity rewritten=club.heiqi.qz_architect.storage.png.PngCardRewriter.rename(target,identity,name);return describe(target,rewritten);}},success,fail);
    }
    public void export(BlueprintIdentity identity,Path destination,Consumer<Path> success,Consumer<String> fail){
        Objects.requireNonNull(identity);final Path requested=Objects.requireNonNull(destination).toAbsolutePath().normalize();
        submit("导出 card="+identity.id+" destination="+requested,()->{synchronized(publication){
            Path source=cards.resolve(identity.id+".png");if(!identity.equals(CardValidator.validate(source)))throw new IOException("蓝图身份已变化，请刷新");
            if(requested.startsWith(cards))throw new IOException("导出目标不能位于本地托管库内");
            if(!requested.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".png"))throw new IOException("导出目标必须是PNG文件路径");
            Path parent=requested.getParent().toRealPath();Path target=parent.resolve(requested.getFileName());
            if(parent.startsWith(cards.toRealPath()))throw new IOException("导出目标不能位于本地托管库内");
            if(Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new IOException("目标文件已存在，请选择新路径");
            Path temp=Files.createTempFile(parent,".export-temp-",".png");
            try{
                // 复制原文件，不重新编码封面或包装；只有完整校验通过才发布。
                Files.copy(source,temp,StandardCopyOption.REPLACE_EXISTING);if(!identity.equals(CardValidator.validate(temp)))throw new IOException("导出期间蓝图身份变化");
                if(Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new IOException("目标文件已存在，请选择新路径");
                // ATOMIC_MOVE对已存在目标的行为依平台而异；导出优先保证拒绝覆盖，不使用该选项。
                Files.move(temp,target);return target;
            }finally{Files.deleteIfExists(temp);}
        }},success,fail);
    }
    public void delete(BlueprintIdentity identity,Consumer<BlueprintIdentity> success,Consumer<String> fail){
        Objects.requireNonNull(identity);submit("删除 card="+identity.id,()->{synchronized(publication){
            Path target=cards.resolve(identity.id+".png");if(!identity.equals(CardValidator.validate(target)))throw new IOException("蓝图身份已变化，请刷新");
            Files.delete(target);return identity;
        }},success,fail);
    }
    private static Card describe(Path path,BlueprintIdentity valid)throws IOException{
        try(PngCardReader card=new PngCardReader(path);BodyReader body=new BodyReader(card)){
            if(!valid.equals(card.identity()))throw new IOException("读取期间卡片身份变化");
            return new Card(new ToolMessage.LibraryRow(valid,card.owner(),ToolMessage.bounded(card.name(),ToolMessage.MAX_NAME),
                body.sizeX(),body.sizeY(),body.sizeZ(),card.length()),path);
        }
    }
    private interface Work<T>{T run()throws IOException;}
    private <T> void submit(String operation,Work<T> work,Consumer<T> success,Consumer<String> fail){
        Objects.requireNonNull(success);Objects.requireNonNull(fail);
        UUID request=UUID.randomUUID();long started=System.nanoTime();LOG.info("本地卡片开始 请求={} 操作={}",request,operation);
        try{
            worker.execute(()->{
                T result;
                try{result=work.run();}
                catch(IOException|RuntimeException e){LOG.error("本地卡片失败 请求="+request+" 操作="+operation+" 耗时毫秒="+(System.nanoTime()-started)/1_000_000L,e);mailbox.accept(()->fail.accept(message(e)));return;}
                LOG.info("本地卡片完成 请求={} 操作={} 耗时毫秒={}",request,operation,(System.nanoTime()-started)/1_000_000L);
                mailbox.accept(()->success.accept(result));
            });
        }catch(RejectedExecutionException e){LOG.warn("本地卡片请求未受理 请求={} 操作={} 原因=文件工作队列已满",request,operation);mailbox.accept(()->fail.accept("文件工作队列已满，请稍后重试"));}
    }
    private static String message(Exception error){
        if(error instanceof java.nio.file.AccessDeniedException)return "文件正在使用或无法替换；结束相关预览、建造或传输后再试";
        String text=error.getMessage();return ToolMessage.bounded(text==null?"本地卡片操作失败":text,1024);
    }
}
