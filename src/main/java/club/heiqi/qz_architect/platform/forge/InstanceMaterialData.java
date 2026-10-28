package club.heiqi.qz_architect.platform.forge;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.WorldSavedData;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;

/** 实例物品随世界正常保存；容器归服务器宿主线程，作业扣料后同样标记世界数据。 */
public final class InstanceMaterialData extends WorldSavedData {
    private static final String NAME="qz-architect-instance-materials";
    private final Map<UUID,MaterialContainer> containers=new LinkedHashMap<>();
    private boolean loaded;
    public InstanceMaterialData(String name){super(name);}
    static InstanceMaterialData open(WorldServer world){
        InstanceMaterialData data=(InstanceMaterialData)world.loadItemData(InstanceMaterialData.class,NAME);
        if(data==null){
            java.io.File file=world.getSaveHandler().getMapFileFromName(NAME);
            if(file!=null&&file.exists())throw new IllegalArgumentException("实例材料存档读取失败，保留原文件");
            data=new InstanceMaterialData(NAME);data.loaded=true;world.setItemData(NAME,data);data.markDirty();
        }
        if(!data.loaded)throw new IllegalArgumentException("实例材料存档无效，保留原文件");
        return data;
    }
    MaterialContainer container(UUID id){return containers.computeIfAbsent(id,key->new MaterialContainer());}
    @Override public void readFromNBT(NBTTagCompound root){
        if(!root.hasKey("format",3)||root.getInteger("format")!=1||!root.hasKey("instances",9))
            throw new IllegalArgumentException("实例库存格式无效");
        Map<UUID,MaterialContainer> restored=new LinkedHashMap<>();
        NBTTagList instances=compounds(root,"instances");
        for(int i=0;i<instances.tagCount();i++){
            NBTTagCompound record=instances.getCompoundTagAt(i);UUID id=UUID.fromString(record.getString("id"));
            if(!record.hasKey("items",9)||!record.hasKey("revision",4))throw new IllegalArgumentException("实例库存记录不完整："+id);
            Map<String,MaterialContainer.Entry> entries=new LinkedHashMap<>();NBTTagList items=compounds(record,"items");
            for(int j=0;j<items.tagCount();j++){
                NBTTagCompound item=items.getCompoundTagAt(j);String identity=item.getString("identity");int damage=item.getInteger("damage");
                if(!item.hasKey("identity",8)||!item.hasKey("damage",3)||!identity.contains(":")||damage<0||!item.hasKey("count",4)||item.hasKey("data")&&!item.hasKey("data",7))throw new IllegalArgumentException("实例物品身份无效："+id);
                byte[] data=item.hasKey("data",7)?item.getByteArray("data"):null;
                if(data!=null&&data.length>club.heiqi.qz_architect.core.material.MaterialDemand.MAX_DATA_BYTES)throw new IllegalArgumentException("实例物品资料超限："+id);
                String key=ForgeMaterialItems.key(identity,damage,data);
                if(entries.put(key,new MaterialContainer.Entry(new MaterialContainer.Key(key,identity,damage,data),item.getLong("count")))!=null)
                    throw new IllegalArgumentException("实例库存身份重复："+id);
            }
            if(restored.put(id,new MaterialContainer(record.getLong("revision"),entries))!=null)throw new IllegalArgumentException("实例库存重复："+id);
        }
        containers.clear();containers.putAll(restored);loaded=true;
    }
    private static NBTTagList compounds(NBTTagCompound root,String key){
        if(!root.hasKey(key,9))throw new IllegalArgumentException("库存列表缺失："+key);
        NBTTagList list=(NBTTagList)root.getTag(key);
        if(list.tagCount()>0&&list.func_150303_d()!=10)throw new IllegalArgumentException("库存列表元素类型无效："+key);
        return list;
    }
    @Override public void writeToNBT(NBTTagCompound root){
        if(!loaded)throw new IllegalArgumentException("无效库存保持原存档");
        root.setInteger("format",1);
        NBTTagList instances=new NBTTagList();
        for(Map.Entry<UUID,MaterialContainer> pair:containers.entrySet()){
            NBTTagCompound record=new NBTTagCompound();record.setString("id",pair.getKey().toString());record.setLong("revision",pair.getValue().revision());
            NBTTagList items=new NBTTagList();
            for(MaterialContainer.Entry entry:pair.getValue().snapshot().values()){
                NBTTagCompound item=new NBTTagCompound();item.setString("identity",entry.item.identity);item.setInteger("damage",entry.item.damage);item.setLong("count",entry.count);
                byte[] data=entry.item.tag();if(data!=null)item.setByteArray("data",data);items.appendTag(item);
            }
            record.setTag("items",items);instances.appendTag(record);
        }
        root.setTag("instances",instances);
    }
}
