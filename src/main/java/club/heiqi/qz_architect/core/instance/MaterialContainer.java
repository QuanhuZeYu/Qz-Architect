package club.heiqi.qz_architect.core.instance;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 宿主线程持有的数据库式物品库存，容量按需求扩展，精确标签由平台规范化。 */
public final class MaterialContainer {
    public static final class Key {
        public final String key,identity;public final int damage;private final byte[] tag;
        public Key(String key,String identity,int damage,byte[] tag){this.key=Objects.requireNonNull(key);this.identity=Objects.requireNonNull(identity);this.damage=damage;this.tag=tag==null?null:tag.clone();}
        public byte[] tag(){return tag==null?null:tag.clone();}
        public boolean hasData(){return tag!=null;}
    }
    public static final class Entry {
        public final Key item;public final long count;
        public Entry(Key item,long count){if(count<=0)throw new IllegalArgumentException("库存数量须为正");this.item=Objects.requireNonNull(item);this.count=count;}
    }
    private final Map<String,Entry> entries=new LinkedHashMap<>();private long revision;
    public MaterialContainer(){this(0,Collections.emptyMap());}
    public MaterialContainer(long revision,Map<String,Entry> restored){if(revision<0)throw new IllegalArgumentException("库存版本无效");this.revision=revision;for(Entry entry:restored.values())entries.put(entry.item.key,entry);}
    public long revision(){return revision;}
    public boolean empty(){return entries.isEmpty();}
    public Entry entry(String key){return entries.get(key);}
    public Map<String,Entry> snapshot(){return Collections.unmodifiableMap(new LinkedHashMap<>(entries));}
    /** 宿主线程按只读视图遍历，调用方按页停止以复用现有库存。 */
    public Iterable<Entry> entries(){return Collections.unmodifiableCollection(entries.values());}
    public Entry first(){return entries.isEmpty()?null:entries.values().iterator().next();}
    public void checkAdd(Key item,long count){Entry old=entries.get(item.key);if(old!=null&&(!old.item.identity.equals(item.identity)||old.item.damage!=item.damage||!java.util.Arrays.equals(old.item.tag(),item.tag())))throw new IllegalArgumentException("精确物品身份冲突");if(count<=0)throw new IllegalArgumentException("数量无效");Math.addExact(old==null?0:old.count,count);Math.incrementExact(revision);}
    public void add(Key item,long count){checkAdd(item,count);if(count<=0)throw new IllegalArgumentException("投入数量无效");Entry old=entries.get(item.key);long total=Math.addExact(old==null?0:old.count,count),next=Math.incrementExact(revision);entries.put(item.key,new Entry(item,total));revision=next;}
    public void remove(String key,long count){Entry old=entries.get(key);if(old==null||count<=0||count>old.count)throw new IllegalArgumentException("取出数量超出库存");long next=Math.incrementExact(revision);if(count==old.count)entries.remove(key);else entries.put(key,new Entry(old.item,old.count-count));revision=next;}
}
