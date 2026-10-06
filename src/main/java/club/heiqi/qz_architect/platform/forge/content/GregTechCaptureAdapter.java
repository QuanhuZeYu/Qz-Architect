package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import club.heiqi.qz_architect.content.gregtech.GregTechContracts;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** GT 专用责任与原版使用同一入口；只解释已由宿主明确分类的 BasicMachine。 */
public final class GregTechCaptureAdapter {
    private GregTechCaptureAdapter() {}
    public static void register(ContentRegistry<VanillaCaptureAdapter.Capability> capture) {
        capture.register("gregtech:gt.blockmachines","qz:gregtech",null,(cell,assembler) -> {
            SemanticValue properties=GregTechCapture.basicMachine(cell.machineName,cell.nbt);
            if (properties == null) return null;
            RecordRef ref=assembler.content(GregTechContracts.BASIC_MACHINE,properties);
            ArrayList<String> fields=new ArrayList<>();
            String[][] mappings={ {"facing","mFacing"},{"main_facing","mMainFacing"},{"work_allowed","mWorks"},
                {"auto_output_items","mItemTransfer"},{"auto_output_fluids","mFluidTransfer"},{"input_from_output_side","mAllowInputFromOutputSide"} };
            for (String[] mapping:mappings) if (properties.propertyValues().containsKey(mapping[0])) fields.add(mapping[1]);
            VanillaCaptureAdapter.remaining(cell,assembler,NbtSnapshot.remaining(cell.nbt,fields.toArray(new String[0])));
            return ref;
        });
    }
}
