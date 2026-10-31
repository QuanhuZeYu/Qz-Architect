package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.stats.AchievementList;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;

import club.heiqi.qz_architect.core.instance.MaterialContainer;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.Event.Result;
import cpw.mods.fml.common.registry.EntityRegistry;

/**
 * 一种精确材料的一份掉落。宿主用有界 int 窗口接入正常提取，总数由窗口与 long 储备共同持有。
 * DataWatcher 只同步单件原型，数量独立写入 NBT；物理、寿命、伤害与销毁沿 EntityItem。
 */
public final class MergedMaterialItem extends EntityItem {

    // 普通实体反向合并时，较大源会虚调用本类；较小源与窗口相加始终不溢出 int。
    private static final int WINDOW_LIMIT = Integer.MAX_VALUE / 2;
    private MaterialContainer.Key item;
    private ItemStack window;
    private long reserve;
    private boolean picking, writing;

    public static void register(Object mod) {
        EntityRegistry.registerModEntity(MergedMaterialItem.class, "material_drop", 0, mod, 64, 20, true);
    }

    public MergedMaterialItem(World world) {
        super(world);
    }

    public MergedMaterialItem(World world, double x, double y, double z, MaterialContainer.Key item,
        ItemStack prototype, long count) {
        super(world, x, y, z, prototype);
        if (count <= 0 || !prototype.isStackable() || prototype.isItemDamaged())
            throw new IllegalArgumentException("聚合掉落需要可堆叠的完整物品");
        this.item = item;
        window = prototype;
        window.stackSize = (int) Math.min(count, WINDOW_LIMIT);
        reserve = count - window.stackSize;
    }

    @Override
    public ItemStack getEntityItem() {
        if (worldObj.isRemote || window == null || writing) return super.getEntityItem();
        if (!picking && !isDead) refill();
        return window;
    }

    private long count() {
        if (window.stackSize < 0) throw new IllegalStateException("聚合掉落窗口数量为负");
        return Math.addExact(reserve, window.stackSize);
    }

    private void refill() {
        long total = count();
        window.stackSize = (int) Math.min(total, WINDOW_LIMIT);
        reserve = total - window.stackSize;
        if (total == 0) super.setDead();
    }

    @Override
    public void setEntityItemStack(ItemStack stack) {
        // 父构造器及客户端只维护合法的展示原型，绝不把大窗口交给 Count byte。
        if (worldObj.isRemote || item == null) {
            ItemStack prototype = stack.copy();
            prototype.stackSize = 1;
            super.setEntityItemStack(prototype);
            return;
        }
        if (isDead) return;
        if (stack.stackSize < 0 || stack.stackSize > WINDOW_LIMIT)
            throw new IllegalArgumentException("聚合掉落提取窗口越界");
        try {
            ItemStack prototype = stack.copy();
            prototype.stackSize = 1;
            MaterialContainer.Key actual = ForgeStoredItems.key(prototype);
            if (actual == null || !item.key.equals(actual.key))
                throw new IllegalArgumentException("聚合掉落的精确物品身份已变化");
            window = stack;
            if (!picking) refill();
            super.setEntityItemStack(prototype);
        } catch (IOException failure) {
            throw new IllegalStateException("聚合掉落提取身份读取失败：" + item.identity, failure);
        }
    }

    @Override
    public boolean combineItems(EntityItem other) {
        return false;
    }

    @Override
    public void onUpdate() {
        if (!worldObj.isRemote && window != null && !isDead) refill();
        if (!isDead) super.onUpdate();
        if (!worldObj.isRemote && window != null && !isDead) refill();
    }

    @Override
    public void onCollideWithPlayer(EntityPlayer player) {
        if (worldObj.isRemote || isDead || delayBeforeCanPickup > 0) return;
        refill();
        long total = count();
        if (total == 0) return;
        ItemStack prototype = super.getEntityItem();
        int ordinaryLimit = Math.min(Byte.MAX_VALUE, prototype.getMaxStackSize());
        if (ordinaryLimit <= 0) throw new IllegalStateException("聚合掉落的普通栈上限无效");
        int offered = (int) Math.min(total, ordinaryLimit);
        window.stackSize = offered;
        reserve = total - offered;
        picking = true;
        try {
            EntityItemPickupEvent event = new EntityItemPickupEvent(player, this);
            if (MinecraftForge.EVENT_BUS.post(event) || isDead) return;
            String owner = func_145798_i();
            if (owner != null && lifespan - age > 200 && !owner.equals(player.getCommandSenderName())) return;
            if (event.getResult() != Result.ALLOW && window.stackSize > 0) {
                // 事件处理器可能已改变背包；重新限制普通 offer，差额继续由储备持有。
                int accepted = capacity(player, window, window.stackSize);
                reserve = Math.addExact(reserve, window.stackSize - accepted);
                window.stackSize = accepted;
                if (accepted > 0) player.inventory.addItemStackToInventory(window);
            }
            int moved = Math.toIntExact(total - count());
            if (moved <= 0) return;
            player.inventory.markDirty();
            pickupAchievements(player, prototype.getItem());
            FMLCommonHandler.instance().firePlayerItemPickupEvent(player, this);
            worldObj.playSoundAtEntity(player, "random.pop", 0.2F,
                ((rand.nextFloat() - rand.nextFloat()) * 0.7F + 1.0F) * 2.0F);
            // 原版 collect 包会立即移除客户端实体；部分提取仅同步背包，余量继续使用原实体。
            if (count() == 0) {
                player.onItemPickup(this, moved);
                super.setDead();
            } else if (player instanceof EntityPlayerMP) {
                ((EntityPlayerMP) player).inventoryContainer.detectAndSendChanges();
            }
        } finally {
            picking = false;
            if (!isDead) refill();
        }
    }

    private void pickupAchievements(EntityPlayer player, Item picked) {
        // EntityItem 将成就与 collect 包耦合；保留拾取成就，collect 仅在本实体全部取尽时发送。
        if (picked == Item.getItemFromBlock(Blocks.log) || picked == Item.getItemFromBlock(Blocks.log2))
            player.triggerAchievement(AchievementList.mineWood);
        else if (picked == Items.leather) player.triggerAchievement(AchievementList.killCow);
        else if (picked == Items.blaze_rod) player.triggerAchievement(AchievementList.blazeRod);
        else if (picked == Items.diamond) {
            player.triggerAchievement(AchievementList.diamonds);
            String thrower = func_145800_j();
            EntityPlayer giver = thrower == null ? null : worldObj.getPlayerEntityByName(thrower);
            if (giver != null && giver != player) giver.triggerAchievement(AchievementList.field_150966_x);
        }
    }

    private static int capacity(EntityPlayer player, ItemStack offered, int requested) {
        // 创造模式连部分插入后的余量也会快捷清零；普通 offer 必须完全落在真实容量内。
        int available = 0;
        int inventoryLimit = player.inventory.getInventoryStackLimit();
        for (ItemStack stored : player.inventory.mainInventory) {
            int room = 0;
            if (stored == null) room = Math.min(offered.getMaxStackSize(), inventoryLimit);
            else if (stored.isStackable() && stored.isItemEqual(offered)
                && ItemStack.areItemStackTagsEqual(stored, offered))
                room = Math.max(0, Math.min(stored.getMaxStackSize(), inventoryLimit) - stored.stackSize);
            available += Math.min(requested - available, room);
            if (available == requested) break;
        }
        return available;
    }

    @Override
    public void writeEntityToNBT(NBTTagCompound root) {
        long total = count();
        writing = true;
        try {
            super.writeEntityToNBT(root);
        } finally {
            writing = false;
        }
        // 精确资料只存一份，注册名代替当前运行期数字 ID；父类仍保存年龄、寿命和所有者。
        root.removeTag("Item");
        root.setLong("MaterialCount", total);
        root.setString("MaterialIdentity", item.identity);
        root.setInteger("MaterialDamage", item.damage);
        byte[] data = item.tag();
        if (data != null) root.setByteArray("MaterialData", data);
    }

    @Override
    public void readEntityFromNBT(NBTTagCompound root) {
        if (!root.hasKey("MaterialCount", 4) || !root.hasKey("MaterialIdentity", 8)
            || !root.hasKey("MaterialDamage", 3) || root.hasKey("MaterialData") && !root.hasKey("MaterialData", 7))
            throw new IllegalArgumentException("聚合掉落存档格式无效");
        long total = root.getLong("MaterialCount");
        String identity = root.getString("MaterialIdentity");
        int damage = root.getInteger("MaterialDamage");
        byte[] data = root.hasKey("MaterialData", 7) ? root.getByteArray("MaterialData") : null;
        if (total <= 0 || damage < 0 || data != null
            && data.length > club.heiqi.qz_architect.core.material.MaterialDemand.MAX_DATA_BYTES)
            throw new IllegalArgumentException("聚合掉落数量或物品资料无效");
        item = new MaterialContainer.Key(ForgeMaterialItems.key(identity, damage, data), identity, damage, data);
        final ItemStack prototype;
        try {
            prototype = ForgeStoredItems.restore(item, 1);
        } catch (IOException failure) {
            throw new IllegalArgumentException("聚合掉落物品恢复失败：" + identity, failure);
        }
        if (prototype == null || !prototype.isStackable() || prototype.isItemDamaged())
            throw new IllegalArgumentException("聚合掉落物品当前无法精确恢复：" + identity);
        reserve = 0;
        root.setTag("Item", prototype.writeToNBT(new NBTTagCompound()));
        try {
            super.readEntityFromNBT(root);
        } finally {
            root.removeTag("Item");
        }
        window.stackSize = (int) Math.min(total, WINDOW_LIMIT);
        reserve = total - window.stackSize;
    }
}
