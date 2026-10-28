package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 服务器宿主线程负责材料转移；玩家槽位与实例容器在同一机会更新，版本与精确键校验过期意图。 */
final class InstanceMaterialService {
    private final InstanceMaterialData data;
    InstanceMaterialService(InstanceMaterialData data){this.data=data;}
    Materials.Page page(InstanceFacts facts,EntityPlayerMP player,String cursor,boolean locked)throws IOException {
        MaterialContainer container=data.container(facts.id);int offset=0;
        if(cursor!=null&&!cursor.isEmpty()){
            String[] parts=cursor.split(":",-1);
            // 分页位置可跨库存版本保留；转移时由 current 核验版本，并校验精确物品键。
            try{if(parts.length!=2||Long.parseLong(parts[0])<0)throw new IllegalArgumentException("实例库存游标无效");offset=Integer.parseInt(parts[1]);}
            catch(NumberFormatException error){throw new IllegalArgumentException("实例库存游标无效",error);}
            if(offset<0)throw new IllegalArgumentException("实例库存游标无效");
        }
        List<Materials.Row> rows=new ArrayList<>();int visited=0;boolean more=false;
        for(MaterialContainer.Entry entry:container.entries()){
            if(visited++<offset)continue;
            if(rows.size()==Materials.MAX_ROWS){more=true;break;}
            rows.add(new Materials.Row(entry.item.key,entry.item.identity,entry.item.damage,entry.item.hasData(),0,entry.count));
        }
        List<Materials.Source> sources=new ArrayList<>();
        for(int slot=0;slot<player.inventory.mainInventory.length;slot++){
            ItemStack stack=player.inventory.mainInventory[slot];MaterialContainer.Key key=ForgeStoredItems.key(stack);
            if(key==null)continue;
            sources.add(new Materials.Source(slot,key.key,key.identity,key.damage,key.hasData(),key.identity,stack.stackSize));
        }
        String next=more?container.revision()+":"+(offset+rows.size()):"";
        return new Materials.Page(facts.id,null,container.revision(),facts.revision,ScanResults.Availability.READY,false,more,!container.empty(),locked,next,"","",rows,sources);
    }
    private MaterialContainer current(InstanceFacts facts,long revision,boolean locked){
        if(locked)throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
        MaterialContainer container=data.container(facts.id);
        if(container.revision()!=revision)throw new IllegalArgumentException("实例库存已变化，请刷新");return container;
    }
    Materials.Result fill(InstanceFacts facts,EntityPlayerMP player,int slot,String expected,long revision,boolean locked)throws IOException {
        MaterialContainer container=current(facts,revision,locked);
        if(slot<0||slot>=player.inventory.mainInventory.length)throw new IllegalArgumentException("背包槽位无效");
        ItemStack stack=player.inventory.mainInventory[slot];MaterialContainer.Key item=ForgeStoredItems.key(stack);
        if(item==null||!item.key.equals(expected))throw new IllegalArgumentException("背包物品已变化，请刷新");
        if(ForgeStoredItems.restore(item,1)==null)throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留背包物品");
        int moved=stack.stackSize;container.checkAdd(item,moved);
        container.add(item,moved);player.inventory.mainInventory[slot]=null;changed(player);
        return result(facts,container,moved,moved);
    }
    Materials.Result withdraw(InstanceFacts facts,EntityPlayerMP player,String key,long revision,boolean locked)throws IOException {
        MaterialContainer container=current(facts,revision,locked);MaterialContainer.Entry entry=container.entry(key);
        if(entry==null)throw new IllegalArgumentException("库存物品已变化，请刷新");
        ItemStack sample=ForgeStoredItems.restore(entry.item,1);
        if(sample==null)throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留实例库存");
        int requested=(int)Math.min(entry.count,Math.min(sample.getMaxStackSize(),player.inventory.getInventoryStackLimit()));
        if(requested<=0)throw new IllegalArgumentException("物品栈数量上限无效");
        ItemStack[] replacement=player.inventory.mainInventory.clone();int remaining=requested;
        // 独立计划先填同类栈、再填空位，确认后统一转移；原版便捷入口在创造模式满背包时会丢弃物品。
        for(int phase=0;phase<2&&remaining>0;phase++)for(int slot=0;slot<replacement.length&&remaining>0;slot++){
            ItemStack stack=replacement[slot];if((phase==0)!=(stack!=null))continue;
            if(stack!=null){MaterialContainer.Key actual=ForgeStoredItems.key(stack);if(actual==null||!key.equals(actual.key)||!stack.isStackable())continue;}
            int capacity=stack==null?requested:Math.min(stack.getMaxStackSize(),player.inventory.getInventoryStackLimit())-stack.stackSize;
            int moved=Math.min(remaining,Math.max(0,capacity));if(moved==0)continue;
            ItemStack next=ForgeStoredItems.restore(entry.item,(stack==null?0:stack.stackSize)+moved);
            if(next==null)throw new IllegalArgumentException("物品资料重建失败，保留原库存");replacement[slot]=next;remaining-=moved;
        }
        int moved=requested-remaining;
        if(moved>0){container.remove(key,moved);System.arraycopy(replacement,0,player.inventory.mainInventory,0,replacement.length);changed(player);}
        return result(facts,container,moved,requested);
    }
    private void changed(EntityPlayerMP player){data.markDirty();player.inventory.markDirty();player.inventoryContainer.detectAndSendChanges();}
    private static Materials.Result result(InstanceFacts facts,MaterialContainer container,long moved,long requested){
        return new Materials.Result(facts.id,moved==requested?Materials.Code.OK:Materials.Code.PARTIAL,moved,requested,container.revision(),"");
    }
}
