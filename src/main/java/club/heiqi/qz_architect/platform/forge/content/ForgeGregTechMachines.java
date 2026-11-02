package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.content.gregtech.GregTechMachines;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/** GT加载完成后通过既有内容注册revision发布；每个内容快照共用同一份不可变构造与成品映射。 */
public final class ForgeGregTechMachines implements ForgeBlockContent.Adapter {
    public static final String HOST = "gregtech:gt.blockmachines";
    private static final String API = "gregtech.api.GregTechAPI", BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachine";
    private static final ForgeGregTechMachines MISSING = new ForgeGregTechMachines(null, Collections.emptyMap());
    private final Object[] registry;
    private final Map<String, Definition> machines;

    private ForgeGregTechMachines(Object[] registry, Map<String, Definition> machines) {
        this.registry = registry;
        this.machines = Collections.unmodifiableMap(new HashMap<>(machines));
    }

    public static ForgeGregTechMachines unavailable() { return MISSING; }

    /** FML加载完成是GT构造注册的发布边界；后继替换仍经ForgeBlockContent.register使现有缓存失效。 */
    public static void initialize() {
        ModContainer mod = Loader.instance().getIndexedModList().get("gregtech");
        if (mod == null || !"5.09.54.265".equals(mod.getVersion())) return;
        try {
            Object[] prototypes = (Object[]) Class.forName(API).getField("METATILEENTITIES").get(null);
            Map<String, Definition> values = new HashMap<>();
            Set<String> names = new HashSet<>(), duplicate = new HashSet<>();
            for (int id = 0; id < prototypes.length; id++) {
                Object prototype = prototypes[id];
                if (prototype == null) continue;
                String name = (String) prototype.getClass().getMethod("getMetaName").invoke(prototype);
                if (name == null || name.isEmpty()) continue;
                if (!names.add(name)) duplicate.add(name);
                if (!inherits(prototype.getClass(), BASIC)) continue;
                ItemStack stack = (ItemStack) prototype.getClass().getMethod("getStackForm", long.class).invoke(prototype, 1L);
                int type = ((Number) prototype.getClass().getMethod("getTileEntityBaseType").invoke(prototype)).intValue();
                if (stack == null || stack.stackSize != 1 || stack.getItemDamage() != id || type < 0 || type > 15
                    || !stack.getItem().getClass().getName().equals("gregtech.common.blocks.ItemMachines")) continue;
                MaterialContainer.Key key = ForgeStoredItems.key(stack);
                if (key == null || ForgeStoredItems.restore(key, 1) == null) continue;
                values.put(name, new Definition(prototypes, id, type, prototype, key));
            }
            for (String name : duplicate) values.remove(name);
            ForgeBlockContent.register(club.heiqi.qz_architect.content.gregtech.GregTechContracts.BASIC_MACHINE,
                "qz:gregtech", null, new ForgeGregTechMachines(prototypes, values));
        } catch (ReflectiveOperationException | IOException error) {
            throw new IllegalStateException("读取GT普通机器注册快照失败", cause(error));
        }
    }

    public static boolean inherits(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass())
            if (current.getName().equals(name)) return true;
        return false;
    }

    public Definition definition(SemanticValue state) throws ForgeBlockContent.HostEncodingGap {
        String problem = GregTechMachines.problem(state);
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        String main = SemanticFields.text(state, "main_facing");
        // GTNH2.9.0的265仍以protected isValidMainFacing限制水平面；不探调用setter。
        if (main != null && !java.util.Arrays.asList("north", "south", "west", "east").contains(main))
            throw new ForgeBlockContent.HostEncodingGap("GT普通机器主朝向仅支持水平四面");
        if (main != null && main.equals(SemanticFields.text(state, "facing")))
            throw new ForgeBlockContent.HostEncodingGap("GT普通机器输出面不能与主面相同");
        Definition value = machines.get(SemanticFields.text(state, "machine"));
        if (value == null || registry == null || registry[value.id] != value.prototype)
            throw new ForgeBlockContent.HostEncodingGap("当前GT注册表没有唯一且有效的普通机器构造");
        return value;
    }

    public List<Material> materials(Interpretation content) throws IOException {
        Definition value = definition(content.state);
        return Collections.singletonList(new Material(value.item.identity, value.item.damage, 1, value.item.tag()));
    }

    public String problem(SemanticValue state) {
        try { definition(state); return ""; }
        catch (ForgeBlockContent.HostEncodingGap gap) { return gap.getMessage(); }
    }

    @Override public int encode(SemanticValue state) {
        try { return definition(state).baseType; }
        catch (ForgeBlockContent.HostEncodingGap gap) { return -1; }
    }

    @Override public SemanticValue observe(int metadata, NBTTagCompound data) {
        return SemanticValue.properties(SemanticValue.property("semantic_gap", SemanticValue.text("裸数字GT来源缺少捕获时命名构造映射")));
    }

    public static Throwable cause(Throwable error) {
        return error instanceof InvocationTargetException ? ((InvocationTargetException) error).getCause() : error;
    }

    public static final class Definition {
        private final Object[] registry;
        public final int id, baseType;
        private final Object prototype;
        private final MaterialContainer.Key item;

        Definition(Object[] registry, int id, int baseType, Object prototype, MaterialContainer.Key item) {
            this.registry = registry;
            this.id = id;
            this.baseType = baseType;
            this.prototype = prototype;
            this.item = item;
        }

        public ItemStack stack() throws IOException {
            ItemStack stack = ForgeStoredItems.restore(item, 1);
            if (stack == null || Item.itemRegistry.getObject(item.identity) != stack.getItem())
                throw new ForgeBlockContent.HostEncodingGap("GT成品已失去完整重建能力");
            return stack;
        }

        public boolean matches(TileEntity tile) throws ReflectiveOperationException {
            if (tile == null || !inherits(tile.getClass(), "gregtech.api.metatileentity.BaseMetaTileEntity")) return false;
            Object meta = tile.getClass().getMethod("getMetaTileEntity").invoke(tile);
            return registry[id] == prototype && meta != null && meta.getClass() == prototype.getClass()
                && prototype.getClass().getMethod("getMetaName").invoke(prototype).equals(meta.getClass().getMethod("getMetaName").invoke(meta));
        }

        public boolean place(ItemStack stack, EntityPlayer player, World world, int[] p) throws ReflectiveOperationException {
            return (Boolean) stack.getItem().getClass().getMethod("placeBlockAt", ItemStack.class, EntityPlayer.class,
                World.class, int.class, int.class, int.class, int.class, float.class, float.class, float.class, int.class)
                .invoke(stack.getItem(), stack, player, world, p[0], p[1], p[2], 1, .5F, .5F, .5F, baseType);
        }
    }

    /** 原生默认模式就位后，先主朝向再最终输出面，避免setMainFacing连带改动输出面。 */
    public static void configure(TileEntity tile, SemanticValue state) throws ReflectiveOperationException {
        Object meta = tile.getClass().getMethod("getMetaTileEntity").invoke(tile);
        String main = SemanticFields.text(state, "main_facing");
        if (main != null && !Boolean.TRUE.equals(meta.getClass().getMethod("setMainFacing", ForgeDirection.class).invoke(meta, direction(main))))
            throw new IllegalStateException("GT原生主朝向配置未受理");
        tile.getClass().getMethod("setFrontFacing", ForgeDirection.class).invoke(tile, direction(SemanticFields.text(state, "facing")));
        if (SemanticFields.get(state, "work_allowed") != null)
            tile.getClass().getMethod(SemanticFields.flag(state, "work_allowed") ? "enableWorking" : "disableWorking").invoke(tile);
        for (String[] field : new String[][] { { "auto_output_items", "mItemTransfer" }, { "auto_output_fluids", "mFluidTransfer" },
            { "input_from_output_side", "mAllowInputFromOutputSide" } })
            if (SemanticFields.get(state, field[0]) != null) meta.getClass().getField(field[1]).setBoolean(meta, SemanticFields.flag(state, field[0]));
        tile.markDirty();
    }

    private static ForgeDirection direction(String direction) {
        return ForgeDirection.valueOf(direction.toUpperCase(java.util.Locale.ROOT));
    }
}
