package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.PreviewCompletions;
import club.heiqi.qz_architect.core.instance.ScanResults;

/** 追加时维护磁盘AVL坐标索引。索引只定位行，完成事实仍由账本CRC及RoundProgress提供。
 * 索引与同名轮次的.partial/.scan共用侧文件；缺失或不一致明确失败，绝不回退全账本扫描。 */
public final class PreviewCompletionIndex {
    private static final long HEADER=72,NODE=64,ENTRY=32;
    private static final int MAGIC=0x515A5049;
    private PreviewCompletionIndex(){}
    private static Path side(Path ledger,String suffix){String name=ledger.getFileName().toString();int dot=name.lastIndexOf('.');return ledger.resolveSibling((dot<0?name:name.substring(0,dot))+suffix);}
    public static void delete(Path ledger)throws IOException{IOException failed=null;for(String suffix:new String[]{".preview-tree",".preview-rows"})try{Files.deleteIfExists(side(ledger,suffix));}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}if(failed!=null)throw failed;}
    private static final class Node {
        long x,y,z,left,right,head;int height;
        Node(long x,long y,long z){this.x=x;this.y=y;this.z=z;height=1;}
    }
    public static final class Writer implements AutoCloseable {
        private RandomAccessFile tree,entries;private long root,nodes,rows;private boolean closed;
        private final UUID instance,round;
        public Writer(Path ledger,InstanceFacts facts)throws IOException{
            instance=facts.id;round=facts.round==null?new UUID(0,0):facts.round;
            try{tree=new RandomAccessFile(side(ledger,".preview-tree").toFile(),"rw");entries=new RandomAccessFile(side(ledger,".preview-rows").toFile(),"rw");tree.setLength(HEADER);entries.setLength(0);
                tree.writeInt(MAGIC);tree.writeInt(1);tree.writeLong(instance.getMostSignificantBits());tree.writeLong(instance.getLeastSignificantBits());tree.writeLong(round.getMostSignificantBits());tree.writeLong(round.getLeastSignificantBits());writeHeader();
            }catch(IOException|RuntimeException e){try{close();}catch(IOException close){e.addSuppressed(close);}try{delete(ledger);}catch(IOException close){e.addSuppressed(close);}throw e;}
        }
        public void append(long ordinal,long ledgerOffset,long x,long y,long z,String part,RecordRef ref)throws IOException{
            if(closed||ordinal<0||ledgerOffset<0||x<0||y<0||z<0)throw new IOException("局部索引追加无效");
            // annex不覆盖主体或实体；实体身份由正式行ref读取，不复制语义或内容。
            if(!part.equals("body")&&!part.equals("entity"))return;
            if(rows>=(Long.MAX_VALUE>>>6)-1)throw new IOException("局部索引行数超过游标容量");
            root=insert(root,x,y,z,ordinal,ledgerOffset);writeHeader();
        }
        private void writeHeader()throws IOException{tree.seek(40);tree.writeLong(root);tree.writeLong(nodes);tree.writeLong(rows);tree.writeLong(headerChecksum(instance,round,root,nodes,rows));}
        private Node read(long id)throws IOException{return readNode(tree,id,nodes,rows);}
        private void put(long id,Node n)throws IOException{tree.seek(HEADER+(id-1)*NODE);tree.writeLong(n.x);tree.writeLong(n.y);tree.writeLong(n.z);tree.writeLong(n.left);tree.writeLong(n.right);tree.writeLong(n.head);tree.writeInt(n.height);tree.writeInt(0);tree.writeLong(nodeChecksum(id,n));}
        private int height(long id)throws IOException{return id==0?0:read(id).height;}
        private void update(long id,Node n)throws IOException{n.height=1+Math.max(height(n.left),height(n.right));put(id,n);}
        private long left(long id)throws IOException{Node a=read(id),b=read(a.right);long next=a.right;a.right=b.left;b.left=id;update(id,a);update(next,b);return next;}
        private long right(long id)throws IOException{Node a=read(id),b=read(a.left);long next=a.left;a.left=b.right;b.right=id;update(id,a);update(next,b);return next;}
        private long insert(long id,long x,long y,long z,long ordinal,long offset)throws IOException{
            Node n;if(id==0){id=++nodes;n=new Node(x,y,z);}else n=read(id);
            int comparison=compare(x,y,z,n);
            if(comparison==0){entries.seek(rows*ENTRY);entries.writeLong(ordinal);entries.writeLong(offset);entries.writeLong(n.head);entries.writeLong(checksum(ordinal,offset,n.head,x,y,z));n.head=++rows;put(id,n);return id;}
            if(comparison<0)n.left=insert(n.left,x,y,z,ordinal,offset);else n.right=insert(n.right,x,y,z,ordinal,offset);
            update(id,n);int balance=height(n.left)-height(n.right);
            if(balance>1){if(compare(x,y,z,read(n.left))>0){n.left=left(n.left);put(id,n);}return right(id);}
            if(balance<-1){if(compare(x,y,z,read(n.right))<0){n.right=right(n.right);put(id,n);}return left(id);}return id;
        }
        @Override public void close()throws IOException{if(closed)return;closed=true;IOException failed=null;if(tree!=null)try{try{tree.getFD().sync();}finally{tree.close();}}catch(IOException e){failed=e;}if(entries!=null)try{try{entries.getFD().sync();}finally{entries.close();}}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}tree=null;entries=null;if(failed!=null)throw failed;}
    }
    private static long checksum(long... values){java.util.zip.CRC32 crc=new java.util.zip.CRC32();for(long value:values)for(int shift=56;shift>=0;shift-=8)crc.update((int)(value>>>shift));return crc.getValue();}
    private static int compare(long x,long y,long z,Node n){int result=Long.compare(x,n.x);if(result==0)result=Long.compare(y,n.y);return result==0?Long.compare(z,n.z):result;}
    private static long headerChecksum(UUID instance,UUID round,long root,long nodes,long rows){
        return checksum(MAGIC,1,instance.getMostSignificantBits(),instance.getLeastSignificantBits(),round.getMostSignificantBits(),round.getLeastSignificantBits(),root,nodes,rows);
    }
    private static long nodeChecksum(long id,Node node){return checksum(id,node.x,node.y,node.z,node.left,node.right,node.head,node.height,0);}
    private static Node readNode(RandomAccessFile file,long id,long nodes,long rows)throws IOException{
        if(id<=0||id>nodes)throw new IOException("局部索引节点越界");
        file.seek(Math.addExact(HEADER,Math.multiplyExact(id-1,NODE)));
        Node n=new Node(file.readLong(),file.readLong(),file.readLong());n.left=file.readLong();n.right=file.readLong();n.head=file.readLong();n.height=file.readInt();int reserved=file.readInt();long crc=file.readLong();
        // 先校验完整节点再使用任何指针；CRC绑定节点位置，不能把另一节点拷贝到查询路径上。
        if(reserved!=0||crc!=nodeChecksum(id,n))throw new IOException("局部索引节点CRC错误");
        if(n.x<0||n.y<0||n.z<0||n.left<0||n.left>nodes||n.right<0||n.right>nodes||n.left==id||n.right==id||(n.left!=0&&n.left==n.right)||n.head<=0||n.head>rows||n.height<1||n.height>128)
            throw new IOException("局部索引节点结构无效");
        if((n.left==0&&n.right==0)!=(n.height==1))throw new IOException("局部索引叶节点高度无效");return n;
    }
    public static PreviewCompletions.Page read(Path path,InstanceFacts facts,RoundProgress.Snapshot progress,long px,long py,long pz,long cursor,BooleanSupplier active)throws IOException{
        if(progress==null||facts.round==null||!facts.round.equals(progress.round))throw new IOException("实例缺少当前完成事实");
        long bx=Math.multiplyExact(px,4),by=Math.multiplyExact(py,4),bz=Math.multiplyExact(pz,4);
        if(px<0||py<0||pz<0||bx>=facts.sizeX||by>=facts.sizeY||bz>=facts.sizeZ||cursor<0)throw new IOException("局部完成范围越界");
        try(RandomAccessFile tree=new RandomAccessFile(side(path,".preview-tree").toFile(),"r");RandomAccessFile entries=new RandomAccessFile(side(path,".preview-rows").toFile(),"r");ScanLedger.Reader ledger=new ScanLedger.Reader(path)){
            if(tree.readInt()!=MAGIC||tree.readInt()!=1)throw new IOException("局部索引格式无效");
            UUID instance=new UUID(tree.readLong(),tree.readLong()),round=new UUID(tree.readLong(),tree.readLong());
            long root=tree.readLong(),nodes=tree.readLong(),rows=tree.readLong(),headerCrc=tree.readLong();
            if(headerCrc!=headerChecksum(instance,round,root,nodes,rows))throw new IOException("局部索引头CRC错误");
            if(!instance.equals(facts.id)||!round.equals(progress.round))throw new IOException("局部索引实例或轮次不符");
            if(nodes<0||rows<0||nodes>rows||root<0||root>nodes||(nodes==0)!=(rows==0)||(nodes==0)!=(root==0)||rows>progress.rows||rows<ledger.bodyCells)
                throw new IOException("局部索引根节点或计数无效");
            if(tree.length()!=Math.addExact(HEADER,Math.multiplyExact(nodes,NODE))||entries.length()!=Math.multiplyExact(rows,ENTRY))throw new IOException("局部索引长度不一致");
            if(!ledger.complete||!ledger.instance.equals(facts.id)||!ledger.content.equals(facts.content)||ledger.rows!=progress.rows||ledger.dimension!=facts.dimension||ledger.type!=facts.type||ledger.sizeX!=facts.sizeX||ledger.sizeY!=facts.sizeY||ledger.sizeZ!=facts.sizeZ||!java.util.Arrays.equals(ledger.transform.basis(),facts.transform.basis()))throw new IOException("完成账本不匹配");
            for(club.heiqi.qz_architect.core.space.SpatialTransform.Axis axis:club.heiqi.qz_architect.core.space.SpatialTransform.Axis.values())if(ledger.transform.anchor(axis)!=facts.transform.anchor(axis))throw new IOException("完成账本位置不匹配");
            List<PreviewCompletions.Row> result=new ArrayList<>();int cell=(int)(cursor&63),visits=0;long entry=cursor>>>6;
            while(cell<64){
                if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw new IOException("局部完成用途已结束");
                long x=bx+(cell&3),y=by+((cell>>>2)&3),z=bz+(cell>>>4);
                long node=root,head=0;int depth=0;
                while(node!=0){if(++depth>128)throw new IOException("局部索引出现循环");Node n=readNode(tree,node,nodes,rows);int comparison=compare(x,y,z,n);if(comparison==0){head=n.head;break;}node=comparison<0?n.left:n.right;}
                if(entry==0)entry=head;else if(head==0)throw new IOException("局部索引续页节点不存在");
                while(entry!=0){
                    if(entry>rows)throw new IOException("局部索引游标越界");entries.seek((entry-1)*ENTRY);long ordinal=entries.readLong(),offset=entries.readLong(),next=entries.readLong();if(entries.readLong()!=checksum(ordinal,offset,next,x,y,z))throw new IOException("局部索引行CRC错误");
                    if(ordinal<0||ordinal>=progress.rows||next<0||next>=entry)throw new IOException("局部索引链无效");ScanLedger.Row row=ledger.at(offset);
                    if(row==null||row.target.x!=x||row.target.y!=y||row.target.z!=z)throw new IOException("局部索引与正式行不符");
                    if(progress.done(ordinal)&&(row.part.equals("body")||row.part.equals("entity")))result.add(new PreviewCompletions.Row(x,y,z,row.part.equals("body"),row.target.ref.id));
                    visits++;entry=next;
                    if(visits>=PreviewCompletions.MAX_VISITS||result.size()>=PreviewCompletions.MAX_ROWS){
                        if(entry==0)cell++;long continuation=cell>=64?0:(entry<<6)|cell;
                        return new PreviewCompletions.Page(facts.id,progress.round,progress.revision,px,py,pz,continuation,ScanResults.Availability.READY,result,"");
                    }
                }
                cell++;
            }
            return new PreviewCompletions.Page(facts.id,progress.round,progress.revision,px,py,pz,0,ScanResults.Availability.READY,result,"");
        }
    }
}
