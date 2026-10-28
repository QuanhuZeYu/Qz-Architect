package club.heiqi.qz_architect.storage.construction;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 只存排序键/行号/文件位置的临时顺序索引；128条独立小段归并，最多63个层级，不汇集目标或材料。 */
final class ConstructionRows implements AutoCloseable {
    private static final int BATCH=128;
    private final Path root;private final List<Path> levels=new ArrayList<>();private final BooleanSupplier active;private DataInputStream input;private Path ordered;
    private static final class Entry implements Comparable<Entry>{final long[] key;final long ordinal,offset;Entry(long[] key,long ordinal,long offset){this.key=key;this.ordinal=ordinal;this.offset=offset;}@Override public int compareTo(Entry other){for(int n=0;n<key.length;n++){int compare=Long.compare(key[n],other.key[n]);if(compare!=0)return compare;}return Long.compare(ordinal,other.ordinal);}}
    ConstructionRows(Path ledger,InstanceFacts facts,BooleanSupplier active)throws IOException{
        root=ledger.getParent();this.active=active;try{
            List<Entry> batch=new ArrayList<>(BATCH);try(ScanLedger.Reader reader=new ScanLedger.Reader(ledger)){if(!reader.complete)throw new IOException("恢复排序需要正式完成账本");long ordinal=0;while(true){check();long offset=reader.position();ScanLedger.Row row=reader.next();if(row==null)break;long[] world=facts.transform.cell(row.target.x,row.target.y,row.target.z);int axis=facts.construction.axis.ordinal();long primary=facts.construction.reverse?Math.negateExact(world[axis]):world[axis];long[] key;
                if(facts.construction.chunkSlices){long x=Math.floorDiv(world[0],16),z=Math.floorDiv(world[2],16);long first=axis==2?z:x,second=axis==2?x:z;if(facts.construction.reverse&&axis!=1)first=Math.negateExact(first);key=new long[]{first,second,primary,world[(axis+1)%3],world[(axis+2)%3]};}
                else key=new long[]{0,0,primary,world[(axis+1)%3],world[(axis+2)%3]};batch.add(new Entry(key,ordinal++,offset));if(batch.size()==BATCH){carry(run(batch));batch.clear();}}
            }if(!batch.isEmpty())carry(run(batch));for(Path level:levels)if(level!=null){if(ordered==null)ordered=level;else{Path previous=ordered;ordered=merge(previous,level);Files.delete(previous);Files.delete(level);}}levels.clear();if(ordered==null)ordered=Files.createTempFile(root,"construction-order-",".tmp");input=new DataInputStream(new BufferedInputStream(Files.newInputStream(ordered)));
        }catch(IOException|RuntimeException e){try{close();}catch(IOException close){e.addSuppressed(close);}throw e;}
    }
    private void check()throws IOException{if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException("恢复顺序后台已取消");}
    private Path run(List<Entry> entries)throws IOException{Collections.sort(entries);Path file=Files.createTempFile(root,"construction-order-",".tmp");try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))){for(Entry entry:entries)write(out,entry);}catch(IOException|RuntimeException e){Files.deleteIfExists(file);throw e;}return file;}
    private void carry(Path run)throws IOException{int n=0;while(n<levels.size()&&levels.get(n)!=null){Path old=levels.get(n),next=merge(old,run);Files.delete(old);Files.delete(run);levels.set(n,null);run=next;n++;}if(n==levels.size())levels.add(run);else levels.set(n,run);}
    private Path merge(Path a,Path b)throws IOException{Path file=Files.createTempFile(root,"construction-order-",".tmp");try(DataInputStream left=new DataInputStream(new BufferedInputStream(Files.newInputStream(a)));DataInputStream right=new DataInputStream(new BufferedInputStream(Files.newInputStream(b)));DataOutputStream out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))){Entry x=read(left),y=read(right);while(x!=null||y!=null){check();if(y==null||x!=null&&x.compareTo(y)<=0){write(out,x);x=read(left);}else{write(out,y);y=read(right);}}}catch(IOException|RuntimeException e){Files.deleteIfExists(file);throw e;}return file;}
    private static void write(DataOutputStream out,Entry entry)throws IOException{for(long key:entry.key)out.writeLong(key);out.writeLong(entry.ordinal);out.writeLong(entry.offset);}
    private static Entry read(DataInputStream in)throws IOException{int first=in.read();if(first<0)return null;long value=((long)first)<<56;for(int n=1;n<8;n++)value|=((long)in.readUnsignedByte())<<(56-8*n);long[] key=new long[5];key[0]=value;for(int n=1;n<key.length;n++)key[n]=in.readLong();return new Entry(key,in.readLong(),in.readLong());}
    void rewind()throws IOException{input.close();input=new DataInputStream(new BufferedInputStream(Files.newInputStream(ordered)));}
    long[] next()throws IOException{check();Entry entry=read(input);return entry==null?null:new long[]{entry.ordinal,entry.offset};}
    @Override public void close()throws IOException{IOException failed=null;if(input!=null)try{input.close();}catch(IOException e){failed=e;}input=null;Set<Path> files=new HashSet<>();if(ordered!=null)files.add(ordered);for(Path path:levels)if(path!=null)files.add(path);for(Path file:files)try{Files.deleteIfExists(file);}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}levels.clear();ordered=null;if(failed!=null)throw failed;}
}
