package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;

import club.heiqi.qz_architect.content.gregtech.GregTechContracts;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** GT 与原版共用捕获扩展入口；此适配器解释宿主已确认身份的 BasicMachine。 */
public final class GregTechCaptureAdapter {

    private GregTechCaptureAdapter() {}

    public static void register(ContentRegistry<VanillaCaptureAdapter.Capability> capture) {
        capture.register("gregtech:gt.blockmachines", "qz:gregtech", null, (cell, assembler) -> {
            SemanticValue properties = GregTechCapture.basicMachine(cell.machineName, cell.nbt);
            if (properties == null) return null;
            net.minecraft.nbt.NBTTagCompound data = NbtSnapshot.decode(cell.nbt);
            properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, "properties", ForgeSemanticNbt.project(data));
            properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, "block_entity", SemanticValue.bool(true));
            SemanticValue inventory = InventoryCapture.integerSlots(data, "Inventory", "IntSlot", cell.inventorySlots);
            if (inventory != null) properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, "inventory", inventory);
            else if (data.hasKey("Inventory")) properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, "semantic_gap", SemanticValue.text("GT库存缺少完整槽位声明"));
            java.util.Map<String, SemanticValue> fluids = new java.util.TreeMap<>();
            for (Object key : data.func_150296_c()) if (data.hasKey((String) key, 10)) {
                net.minecraft.nbt.NBTTagCompound fluid = data.getCompoundTag((String) key);
                if (fluid.hasKey("FluidName", 8) && fluid.hasKey("Amount", 3))
                    fluids.put((String) key, ForgeSemanticNbt.project(fluid));
            }
            properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, "fluids", club.heiqi.qz_architect.core.content.SemanticFields.value(fluids));
            properties = club.heiqi.qz_architect.core.content.SemanticFields
                .with(properties, ForgeSourceInput.COMPLETE, SemanticValue.bool(true));
            RecordRef ref = assembler.content(GregTechContracts.BASIC_MACHINE, properties);
            ArrayList<String> fields = new ArrayList<>();
            String[][] mappings = { { "facing", "mFacing" }, { "main_facing", "mMainFacing" },
                { "work_allowed", "mWorks" }, { "auto_output_items", "mItemTransfer" },
                { "auto_output_fluids", "mFluidTransfer" }, { "input_from_output_side", "mAllowInputFromOutputSide" } };
            for (String[] mapping : mappings) if (properties.propertyValues()
                .containsKey(mapping[0])) fields.add(mapping[1]);
            VanillaCaptureAdapter
                .remaining(cell, assembler, NbtSnapshot.remaining(cell.nbt, fields.toArray(new String[0])));
            return ref;
        });
    }
}
