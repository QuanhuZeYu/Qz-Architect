package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.png.BodyByteSource;

/** 目录驻留磁盘；空间查询二分定位页，解压单片段。一个 reader 由单个读取者使用。 */
public final class BodyReader implements ContentReader {
    private final BodyByteSource source;
    private final int cacheLimit;
    private final java.util.function.BooleanSupplier active;
    private final int headerSize;
    private final long sx, sy, sz, recordCount, recordIndex, pageCount, pageIndex;
    private final long attachmentCount, attachmentHeads, attachmentRows, entityCount, entityHeads, entityRows, entityBucketSize;
    private final Map<Long, ContentRecord> cache = new LinkedHashMap<Long, ContentRecord>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, ContentRecord> entry) { return size() > cacheLimit; }
    };
    // 相邻预览局部及 halo 会重复命中同一存储页；只缓存完成引用校验的页，不缓存完整语义正文。
    private final Map<String, RecordRef[]> decodedPages = new LinkedHashMap<String, RecordRef[]>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, RecordRef[]> entry) { return size() > 32; }
    };
    public BodyReader(BodyByteSource source) throws IOException { this(source, 256, () -> true); }
    /** 全内容后台处理可关闭语义正文缓存，并在每次索引/片段读取前检查用途是否失效。 */
    public BodyReader(BodyByteSource source, int cacheLimit, java.util.function.BooleanSupplier active) throws IOException {
        if (cacheLimit < 0 || cacheLimit > 256) throw new IllegalArgumentException("内容缓存数量无效");
        this.source = source; this.cacheLimit = cacheLimit; this.active = java.util.Objects.requireNonNull(active);
        DataInputStream layout = input(0, 8); int magic = layout.readInt();
        if ((magic != BodyWriter.MAGIC && magic != BodyWriter.LEGACY_MAGIC) || layout.readInt() != BodyWriter.PAGE_SIZE)
            throw new IOException("不支持的本体布局");
        headerSize = magic == BodyWriter.LEGACY_MAGIC ? 64 : BodyWriter.HEADER_SIZE;
        DataInputStream in = input(8, headerSize - 8);
        sx = in.readLong(); sy = in.readLong(); sz = in.readLong();
        recordCount = in.readLong(); recordIndex = in.readLong(); pageCount = in.readLong(); pageIndex = in.readLong();
        if (headerSize == 64) {
            // 用户已保存的首轮卡片只读保留，来源正文与身份不重新编码。
            attachmentCount=0; entityCount=0; entityBucketSize=BodyWriter.ENTITY_BUCKET_SIZE;
            attachmentHeads=source.length(); attachmentRows=source.length(); entityHeads=source.length(); entityRows=source.length();
        } else {
            attachmentCount=in.readLong(); attachmentHeads=in.readLong(); attachmentRows=in.readLong();
            entityCount=in.readLong(); entityHeads=in.readLong(); entityRows=in.readLong(); entityBucketSize=in.readLong();
            if (attachmentCount < 0 || entityCount < 0 || entityBucketSize <= 0 || in.readLong() != BodyWriter.SPATIAL_BUCKETS)
                throw new IOException("非法稀疏索引描述");
        }
        if (sx <= 0 || sy <= 0 || sz <= 0 || recordCount < 0 || pageCount <= 0 || recordIndex < headerSize)
            throw new IOException("非法本体描述");
        try {
            if (Math.addExact(recordIndex, Math.multiplyExact(recordCount, BodyWriter.RECORD_INDEX_SIZE)) != pageIndex
                || Math.addExact(pageIndex, Math.multiplyExact(pageCount, BodyWriter.PAGE_INDEX_SIZE)) != attachmentHeads
                || (headerSize != 64 && (Math.addExact(attachmentHeads, BodyWriter.SPATIAL_BUCKETS * 8L) != attachmentRows
                || Math.addExact(attachmentRows, Math.multiplyExact(attachmentCount, BodyWriter.SPATIAL_ROW_SIZE)) != entityHeads
                || Math.addExact(entityHeads, BodyWriter.SPATIAL_BUCKETS * 8L) != entityRows
                || Math.addExact(entityRows, Math.multiplyExact(entityCount, BodyWriter.SPATIAL_ROW_SIZE)) != source.length())))
                throw new IOException("本体目录长度错误");
        } catch (ArithmeticException e) { throw new IOException("本体目录溢出", e); }
    }
    @Override public long sizeX() { return sx; }
    @Override public long sizeY() { return sy; }
    @Override public long sizeZ() { return sz; }
    public long recordCount() { return recordCount; }
    public long pageCount() { return pageCount; }
    public long entityCount() { return entityCount; }
    /** 按存储行逐条读取实体，供调用方有界推进并独立处理损坏记录。 */
    public ContentRecord entity(long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= entityCount) throw new IOException("实体序号越界：" + ordinal);
        DataInputStream row = input(entityRows + ordinal * BodyWriter.SPATIAL_ROW_SIZE + 32, 8);
        return record(new RecordRef(ContentRecord.ENTITY, row.readLong()));
    }
    private DataInputStream input(long offset, int length) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("内容读取用途已结束");
        if (offset < 0 || length < 0 || offset > source.length() - length) throw new IOException("本体读取越界");
        byte[] bytes = new byte[length]; source.readFully(offset, bytes, 0, length);
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    private BodyFrameHeader frameHeader(long offset, int length) throws IOException {
        if (length < BodyFrameHeader.BYTES || length > ValueCodec.MAX_BYTES + BodyFrameHeader.BYTES
            || offset < headerSize || offset > recordIndex - length)
            throw new IOException("非法片段边界");
        return BodyFrameHeader.read(input(offset, BodyFrameHeader.BYTES), length);
    }
    private DataInputStream frame(long offset, int length) throws IOException {
        BodyFrameHeader header = frameHeader(offset, length);
        byte[] stored = new byte[header.storedLength];
        source.readFully(offset + BodyFrameHeader.BYTES, stored, 0, stored.length);
        if (header.encoding == 0) return new DataInputStream(new ByteArrayInputStream(stored));
        byte[] raw = new byte[header.rawLength]; Inflater inflater = new Inflater();
        try {
            inflater.setInput(stored); int done = 0;
            while (done < raw.length) {
                int n = inflater.inflate(raw, done, raw.length - done);
                if (n == 0) break;
                done += n;
            }
            // 多取一字节才能确认声明长度后没有额外解压内容。
            byte[] extra = new byte[1]; int more = inflater.inflate(extra);
            if (done != header.rawLength || more != 0 || !inflater.finished() || inflater.getRemaining() != 0)
                throw new IOException("DEFLATE 长度或结尾错误");
        } catch (DataFormatException e) { throw new IOException("损坏的 DEFLATE 片段", e); }
        finally { inflater.end(); }
        return new DataInputStream(new ByteArrayInputStream(raw));
    }
    private static RecordRef readRef(DataInputStream in) throws IOException {
        try { return new RecordRef(ValueCodec.readText(in), in.readLong()); }
        catch (IllegalArgumentException e) { throw new IOException("非法记录引用", e); }
    }
    /** 解码前读取正式帧声明，调用者可先预留共享快照额度；保守涵盖解压与独立语义值。 */
    public long recordMemoryBytes(RecordRef ref)throws IOException{
        long id=ref.id;if(id<0||id>=recordCount)throw new IOException("悬空记录引用");
        DataInputStream index=input(recordIndex+id*BodyWriter.RECORD_INDEX_SIZE,BodyWriter.RECORD_INDEX_SIZE);long offset=index.readLong();int length=index.readInt();
        BodyFrameHeader header=frameHeader(offset,length);
        return Math.addExact(1024L,Math.multiplyExact(header.rawLength,16L));
    }
    private ContentRecord record(long id) throws IOException {
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用：" + id);
        ContentRecord found = cache.get(id); if (found != null) return found;
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        DataInputStream data = frame(index.readLong(), index.readInt());
        RecordRef ref = readRef(data); String contract = ValueCodec.readText(data);
        try { found = new ContentRecord(ref, contract, ValueCodec.read(data)); }
        catch (IllegalArgumentException e) { throw new IOException("非法内容记录", e); }
        if (ref.id != id || data.available() != 0) throw new IOException("记录索引或正文结尾错误");
        if (cacheLimit != 0 && found.ref.partition.equals(ContentRecord.ENTRY)) cache.put(id, found);
        return found;
    }
    @Override public ContentRecord record(RecordRef ref) throws IOException {
        ContentRecord found = record(ref.id);
        if (!found.ref.equals(ref)) throw new IOException("引用目标分区不匹配");
        return found;
    }
    @Override public void readAttachments(long x, long y, long z, RecordConsumer receiver) throws IOException {
        attachments(x, y, z).advance(Long.MAX_VALUE, receiver);
    }
    /** 桶头只在创建游标时读取，后续按访问行数有界推进。 */
    public AttachmentCursor attachments(long x, long y, long z) throws IOException {
        if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) throw new IllegalArgumentException("附加资料查询越界");
        long link = attachmentCount == 0 ? 0 : input(attachmentHeads + SpillSpatialIndex.bucket(x, y, z) * 8L, 8).readLong();
        return new AttachmentCursor(x, y, z, link);
    }
    public final class AttachmentCursor {
        private final long x, y, z;
        private long link;
        private AttachmentCursor(long x, long y, long z, long link) {
            this.x = x; this.y = y; this.z = z; this.link = link;
        }
        /** 返回是否已读完桶链；非匹配行同样计入本次访问额度。 */
        public boolean advance(long maxVisitedRows, ContentReader.RecordConsumer receiver) throws IOException {
            if (maxVisitedRows < 0) throw new IllegalArgumentException("附加资料访问上限不能为负");
            for (long visited = 0; link != 0 && visited < maxVisitedRows; visited++) {
                if (link < 0 || link > attachmentCount) throw new IOException("稀疏桶引用越界");
                DataInputStream row = input(attachmentRows + (link - 1) * BodyWriter.SPATIAL_ROW_SIZE, BodyWriter.SPATIAL_ROW_SIZE);
                long rx = row.readLong(), ry = row.readLong(), rz = row.readLong(), next = row.readLong(), id = row.readLong();
                if (next < 0 || next >= link) throw new IOException("稀疏桶链不收敛");
                // 已验证的链接先推进，正文或接收方失败后可继续读取后续行。
                link = next;
                if (rx == x && ry == y && rz == z) receiver.accept(record(new RecordRef(ContentRecord.ANNEX, id)));
            }
            return link == 0;
        }
    }
    @Override public void readEntities(double minX,double minY,double minZ,double maxX,double maxY,double maxZ,RecordConsumer receiver) throws IOException {
        readEntitiesUntil(minX,minY,minZ,maxX,maxY,maxZ,Long.MAX_VALUE,Long.MAX_VALUE,record->{receiver.accept(record);return true;});
    }
    @Override public boolean readEntitiesUntil(double minX,double minY,double minZ,double maxX,double maxY,double maxZ,
        long maxResults,long maxVisitedRows,EntityConsumer receiver) throws IOException {
        if(maxResults<0||maxVisitedRows<0)throw new IllegalArgumentException("实体查询上限不能为负");
        if(maxResults==0||maxVisitedRows==0)return false;
        if (!Double.isFinite(minX)||!Double.isFinite(minY)||!Double.isFinite(minZ)||!Double.isFinite(maxX)||!Double.isFinite(maxY)||!Double.isFinite(maxZ)
            || minX<0||minY<0||minZ<0||maxX>sx||maxY>sy||maxZ>sz||minX>=maxX||minY>=maxY||minZ>=maxZ)
            throw new IllegalArgumentException("实体查询半开范围越界或为空");
        if(entityCount==0)return true;
        long bx0=(long)Math.floor(minX/entityBucketSize),by0=(long)Math.floor(minY/entityBucketSize),bz0=(long)Math.floor(minZ/entityBucketSize);
        long bx1=(long)Math.floor(Math.nextDown(maxX)/entityBucketSize),by1=(long)Math.floor(Math.nextDown(maxY)/entityBucketSize),bz1=(long)Math.floor(Math.nextDown(maxZ)/entityBucketSize);
        long visited=0,accepted=0;
        for(long x=bx0;x<=bx1;x++)for(long y=by0;y<=by1;y++)for(long z=bz0;z<=bz1;z++){
            long link=input(entityHeads+SpillSpatialIndex.bucket(x,y,z)*8L,8).readLong();
            while(link!=0){
                if(visited>=maxVisitedRows)return false;visited++;
                if(link<0||link>entityCount)throw new IOException("实体桶引用越界");
                DataInputStream row=input(entityRows+(link-1)*BodyWriter.SPATIAL_ROW_SIZE,BodyWriter.SPATIAL_ROW_SIZE);
                long rx=row.readLong(),ry=row.readLong(),rz=row.readLong(),next=row.readLong(),id=row.readLong();
                if(next<0||next>=link)throw new IOException("实体桶链不收敛");
                if(rx==x&&ry==y&&rz==z){
                    ContentRecord content=record(new RecordRef(ContentRecord.ENTITY,id));double[] p=entityPosition(content.value);
                    if(p[0]>=minX&&p[0]<maxX&&p[1]>=minY&&p[1]<maxY&&p[2]>=minZ&&p[2]<maxZ){
                        accepted++;if(!receiver.accept(content)||accepted>=maxResults)return false;
                    }
                }
                link=next;
            }
        }
        return true;
    }
    /** 顺序枚举实际存储的附加项和实体，各记录一次；不按格位反复扫描稀疏桶。 */
    public void readExtras(RecordConsumer receiver) throws IOException {
        readExtraRows(attachmentRows, attachmentCount, ContentRecord.ANNEX, receiver);
        readExtraRows(entityRows, entityCount, ContentRecord.ENTITY, receiver);
    }
    private void readExtraRows(long rows, long count, String partition, RecordConsumer receiver) throws IOException {
        for (long ordinal = 0; ordinal < count; ordinal++) {
            DataInputStream row = input(rows + ordinal * BodyWriter.SPATIAL_ROW_SIZE + 32, 8);
            receiver.accept(record(new RecordRef(partition, row.readLong())));
        }
    }
    private Page page(long ordinal) throws IOException {
        DataInputStream index = input(pageIndex + ordinal * BodyWriter.PAGE_INDEX_SIZE, BodyWriter.PAGE_INDEX_SIZE);
        return new Page(index.readLong(), index.readLong(), index.readLong(), index.readLong(), index.readInt());
    }
    private RecordRef[] cells(Page page) throws IOException {return cells(page,true);}
    private RecordRef[] cells(Page page,boolean resolve) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("内容读取用途已结束");
        String key = page.x + ":" + page.y + ":" + page.z + ":" + page.offset + ":" + page.length;
        RecordRef[] found = resolve ? decodedPages.get(key) : null;
        if (found != null) return found;
        final int count;
        try { count = BodyWriter.cellCount(page.x, page.y, page.z, sx, sy, sz); }
        catch (IllegalArgumentException e) { throw new IOException("非法页坐标", e); }
        DataInputStream data = frame(page.offset, page.length);
        int paletteSize = data.readInt();
        if (paletteSize <= 0 || paletteSize > count) throw new IOException("非法页内条目表");
        RecordRef[] palette = new RecordRef[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            palette[i] = readRef(data);
            if (palette[i].id<0||palette[i].id>=recordCount||resolve&&!record(palette[i].id).ref.equals(palette[i])) throw new IOException("引用目标分区不匹配");
        }
        RecordRef[] cells = new RecordRef[count];
        int ny=(int)Math.min(BodyWriter.PAGE_SIZE,sy-page.y*BodyWriter.PAGE_SIZE),nz=(int)Math.min(BodyWriter.PAGE_SIZE,sz-page.z*BodyWriter.PAGE_SIZE);
        for (int i = 0; i < count; i++) {
            int local = paletteSize == 1 ? 0 : data.readUnsignedShort();
            if (local >= paletteSize) throw new IOException("页内编号越界");
            cells[i] = palette[local];
            if (resolve&&cells[i].partition.equals(ContentRecord.COMPOSITE)) {
                long x=page.x*BodyWriter.PAGE_SIZE+i/(ny*nz),y=page.y*BodyWriter.PAGE_SIZE+(i/nz)%ny,z=page.z*BodyWriter.PAGE_SIZE+i%nz;
                boolean actual=false;
                for (club.heiqi.qz_architect.core.content.SemanticValue part:field(record(cells[i]).value,"parts",club.heiqi.qz_architect.core.content.SemanticValue.Type.LIST).list()) {
                    long[] position=position(part);
                    if (position[0]==x && position[1]==y && position[2]==z) actual=true;
                }
                if (!actual) throw new IOException("格位引用组合但不是其实际组成");
            }
        }
        if (data.available() != 0) throw new IOException("页正文有多余字节");
        if (resolve) decodedPages.put(key, cells);
        return cells;
    }
    private Page find(long x, long y, long z) throws IOException {
        long low = 0, high = pageCount - 1;
        while (low <= high) {
            long middle = low + (high - low) / 2; Page page = page(middle);
            int compare = Long.compare(page.x, x);
            if (compare == 0) compare = Long.compare(page.y, y);
            if (compare == 0) compare = Long.compare(page.z, z);
            if (compare == 0) return page;
            if (compare < 0) low = middle + 1; else high = middle - 1;
        }
        throw new IOException("空间目录缺页");
    }
    public interface CellRefConsumer {void accept(long x,long y,long z,RecordRef ref)throws IOException;}
    /** 已完整验证身份的卡片用于候选枚举；此处仅解页引用，不提前解码主体或组合成员。 */
    public void readCellRefs(long minX,long minY,long minZ,long maxX,long maxY,long maxZ,CellRefConsumer receiver)throws IOException {
        if(minX<0||minY<0||minZ<0||maxX>=sx||maxY>=sy||maxZ>=sz||maxX<minX||maxY<minY||maxZ<minZ)throw new IllegalArgumentException("查询范围越界");
        for(long px=minX/BodyWriter.PAGE_SIZE;px<=maxX/BodyWriter.PAGE_SIZE;px++)for(long py=minY/BodyWriter.PAGE_SIZE;py<=maxY/BodyWriter.PAGE_SIZE;py++)for(long pz=minZ/BodyWriter.PAGE_SIZE;pz<=maxZ/BodyWriter.PAGE_SIZE;pz++){
            Page page=find(px,py,pz);RecordRef[] refs=cells(page,false);int index=0;
            long bx=px*BodyWriter.PAGE_SIZE,by=py*BodyWriter.PAGE_SIZE,bz=pz*BodyWriter.PAGE_SIZE;
            for(long x=bx;x<bx+Math.min(BodyWriter.PAGE_SIZE,sx-bx);x++)for(long y=by;y<by+Math.min(BodyWriter.PAGE_SIZE,sy-by);y++)for(long z=bz;z<bz+Math.min(BodyWriter.PAGE_SIZE,sz-bz);z++){
                RecordRef ref=refs[index++];if(x>=minX&&x<=maxX&&y>=minY&&y<=maxY&&z>=minZ&&z<=maxZ)receiver.accept(x,y,z,ref);
            }
        }
    }
    @Override public void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver) throws IOException {
        if (minX < 0 || minY < 0 || minZ < 0 || maxX >= sx || maxY >= sy || maxZ >= sz || maxX < minX || maxY < minY || maxZ < minZ)
            throw new IllegalArgumentException("查询范围越界");
        for (long px = minX / BodyWriter.PAGE_SIZE; px <= maxX / BodyWriter.PAGE_SIZE; px++)
            for (long py = minY / BodyWriter.PAGE_SIZE; py <= maxY / BodyWriter.PAGE_SIZE; py++)
                for (long pz = minZ / BodyWriter.PAGE_SIZE; pz <= maxZ / BodyWriter.PAGE_SIZE; pz++) {
                    Page page = find(px, py, pz); RecordRef[] cells = cells(page);
                    long bx = px * BodyWriter.PAGE_SIZE, by = py * BodyWriter.PAGE_SIZE, bz = pz * BodyWriter.PAGE_SIZE;
                    int ny = (int) Math.min(BodyWriter.PAGE_SIZE, sy - by), nz = (int) Math.min(BodyWriter.PAGE_SIZE, sz - bz);
                    for (long x = Math.max(minX, bx); x <= Math.min(maxX, bx + BodyWriter.PAGE_SIZE - 1); x++)
                        for (long y = Math.max(minY, by); y <= Math.min(maxY, by + ny - 1); y++)
                            for (long z = Math.max(minZ, bz); z <= Math.min(maxZ, bz + nz - 1); z++) {
                                int index = (int) (((x - bx) * ny + y - by) * nz + z - bz);
                                receiver.accept(x, y, z, record(cells[index].id));
                            }
                }
    }
    /** 入库时完整检查目录、页覆盖与引用；未知契约仅检查共同结构。 */
    public void validate() throws IOException {
        for (long id = 0; id < recordCount; id++) {
            ContentRecord content = record(id);
            if (content.ref.partition.equals(ContentRecord.COMPOSITE)) validateComposite(content);
            if (content.ref.partition.equals(ContentRecord.ANNEX)) position(content.value);
            if (content.ref.partition.equals(ContentRecord.ENTITY)) entityPosition(content.value);
        }
        if (headerSize != 64) {
            validateSpatial(attachmentHeads, attachmentRows, attachmentCount, ContentRecord.ANNEX);
            validateSpatial(entityHeads, entityRows, entityCount, ContentRecord.ENTITY);
        }
        long x = 0, y = 0, z = 0;
        for (long ordinal = 0; ordinal < pageCount; ordinal++) {
            Page page = page(ordinal);
            if (page.x != x || page.y != y || page.z != z) throw new IOException("空间页顺序或覆盖错误");
            cells(page);
            if (z < (sz - 1) / BodyWriter.PAGE_SIZE) z++;
            else { z = 0; if (y < (sy - 1) / BodyWriter.PAGE_SIZE) y++; else { y = 0; x++; } }
        }
        if (x != (sx - 1) / BodyWriter.PAGE_SIZE + 1 || y != 0 || z != 0) throw new IOException("空间目录未覆盖范围");
    }
    private static club.heiqi.qz_architect.core.content.SemanticValue field(club.heiqi.qz_architect.core.content.SemanticValue value, String name,
        club.heiqi.qz_architect.core.content.SemanticValue.Type type) throws IOException {
        if (value.type != club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES) throw new IOException("分类记录需要属性结构");
        club.heiqi.qz_architect.core.content.SemanticValue found = value.propertyValues().get(name);
        if (found == null || found.type != type) throw new IOException("分类记录属性类型错误：" + name);
        return found;
    }
    private long[] position(club.heiqi.qz_architect.core.content.SemanticValue value) throws IOException {
        club.heiqi.qz_architect.core.content.SemanticValue.Type type=club.heiqi.qz_architect.core.content.SemanticValue.Type.LONG;
        long x=field(value,"x",type).bits(), y=field(value,"y",type).bits(), z=field(value,"z",type).bits();
        if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) throw new IOException("分类归属位置越界");
        return new long[] { x,y,z };
    }
    private double[] entityPosition(club.heiqi.qz_architect.core.content.SemanticValue value) throws IOException {
        club.heiqi.qz_architect.core.content.SemanticValue.Type type=club.heiqi.qz_architect.core.content.SemanticValue.Type.DOUBLE;
        double x=Double.longBitsToDouble(field(value,"x",type).bits()),y=Double.longBitsToDouble(field(value,"y",type).bits()),z=Double.longBitsToDouble(field(value,"z",type).bits());
        if (!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)||x<0||y<0||z<0||x>=sx||y>=sy||z>=sz) throw new IOException("实体记录位置越界");
        field(value,"yaw",club.heiqi.qz_architect.core.content.SemanticValue.Type.FLOAT);
        field(value,"pitch",club.heiqi.qz_architect.core.content.SemanticValue.Type.FLOAT);
        field(value,"sequence",club.heiqi.qz_architect.core.content.SemanticValue.Type.LONG);
        try { java.util.UUID.fromString(field(value,"source_uuid",club.heiqi.qz_architect.core.content.SemanticValue.Type.TEXT).text()); }
        catch (IllegalArgumentException e) { throw new IOException("实体来源UUID错误",e); }
        return new double[] {x,y,z};
    }
    private void validateComposite(ContentRecord group) throws IOException {
        java.util.List<club.heiqi.qz_architect.core.content.SemanticValue> parts = field(group.value,"parts",
            club.heiqi.qz_architect.core.content.SemanticValue.Type.LIST).list();
        if (parts.isEmpty() || parts.size() > 64) throw new IOException("组合实际组成数量错误");
        java.util.HashSet<String> positions = new java.util.HashSet<>();
        for (club.heiqi.qz_architect.core.content.SemanticValue part : parts) {
            long[] p=position(part); if (!positions.add(p[0]+","+p[1]+","+p[2])) throw new IOException("组合重复组成格位");
            field(part,"role",club.heiqi.qz_architect.core.content.SemanticValue.Type.TEXT);
            RecordRef ref=club.heiqi.qz_architect.core.content.RecordRefs.read(field(part,"content",club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES));
            if (!ref.partition.equals(ContentRecord.ENTRY) && !ref.partition.equals(ContentRecord.SOURCE)) throw new IOException("实际组成必须引用主体内容");
            record(ref);
            Page page=find(p[0]/BodyWriter.PAGE_SIZE,p[1]/BodyWriter.PAGE_SIZE,p[2]/BodyWriter.PAGE_SIZE);
            int ny=(int)Math.min(BodyWriter.PAGE_SIZE,sy-page.y*BodyWriter.PAGE_SIZE),nz=(int)Math.min(BodyWriter.PAGE_SIZE,sz-page.z*BodyWriter.PAGE_SIZE);
            int local=(int)(((p[0]%BodyWriter.PAGE_SIZE)*ny+p[1]%BodyWriter.PAGE_SIZE)*nz+p[2]%BodyWriter.PAGE_SIZE);
            // 此处只核对成员反向归属；完整页验证随后统一解析，避免每个成员递归重解整页组合。
            if (!cells(page,false)[local].equals(group.ref)) throw new IOException("组合实际组成与格位归属不一致");
        }
    }
    private void validateSpatial(long heads, long rows, long count, String partition) throws IOException {
        for (long ordinal=0; ordinal<count; ordinal++) {
            DataInputStream row=input(rows+ordinal*BodyWriter.SPATIAL_ROW_SIZE,BodyWriter.SPATIAL_ROW_SIZE);
            long x=row.readLong(),y=row.readLong(),z=row.readLong(),next=row.readLong(),id=row.readLong();
            if (next < 0 || next > ordinal) throw new IOException("稀疏索引链错误");
            ContentRecord content=record(new RecordRef(partition,id));
            if (partition.equals(ContentRecord.ANNEX)) {
                long[] p=position(content.value); if (p[0]!=x || p[1]!=y || p[2]!=z) throw new IOException("附加索引与记录归属不一致");
            } else {
                double[] p=entityPosition(content.value);
                if ((long)Math.floor(p[0]/entityBucketSize)!=x || (long)Math.floor(p[1]/entityBucketSize)!=y || (long)Math.floor(p[2]/entityBucketSize)!=z)
                    throw new IOException("实体索引与实际位置不一致");
            }
        }
        long reached=0;
        for (int bucket=0; bucket<BodyWriter.SPATIAL_BUCKETS; bucket++) {
            long link=input(heads+bucket*8L,8).readLong();
            while (link!=0) {
                if (link<0 || link>count) throw new IOException("稀疏索引桶错误");
                DataInputStream row=input(rows+(link-1)*BodyWriter.SPATIAL_ROW_SIZE,BodyWriter.SPATIAL_ROW_SIZE);
                long x=row.readLong(),y=row.readLong(),z=row.readLong(),next=row.readLong();
                if (SpillSpatialIndex.bucket(x,y,z)!=bucket || next<0 || next>=link) throw new IOException("稀疏索引桶链错误");
                reached=Math.incrementExact(reached); link=next;
            }
        }
        if (reached!=count) throw new IOException("稀疏索引存在未归桶记录");
    }
    @Override public void close() throws IOException { decodedPages.clear(); cache.clear(); source.close(); }
    private static final class Page {
        final long x, y, z, offset; final int length;
        Page(long x, long y, long z, long offset, int length) { this.x=x; this.y=y; this.z=z; this.offset=offset; this.length=length; }
    }
}
