package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import net.minecraft.nbt.NBTTagCompound;

/** 白名单保存 MalisisDoors 持久外观字段；库存、口令、声音与实时动画时钟由宿主管理。 */
final class MalisisDoorsSnapshot {
    private static final String[] FIELDS = { "id", "x", "y", "z", "state", "centered", "movement", "openingTime",
        "frame", "topMaterial", "bottomMaterial", "frameMetadata", "topMaterialMetadata", "bottomMaterialMetadata",
        "block1", "block2", "metadata1", "metadata2", "BlockID", "BlockMetadata", "FrameType", "Powered", "Duration",
        "TransitionTimer", "VibratingTimer", "InTransition", "Vibrating", "copiedTileEntity", "type", "block", "metadata",
        "mainBlockX", "mainBlockY", "mainBlockZ", "mainBlockMeta", "mainBlockSet", "multiBlock", "direction",
        "minX", "minY", "minZ", "maxX", "maxY", "maxZ",
        // 复制方块提取既有原版模型所需的独立字段，Items 等状态树归完整来源。
        "SkullType", "Rot", "note", "Record", "RecordItem", "Item", "Data", "OutputSignal", "facing", "progress",
        "blockId", "blockData", "extending" };
    private MalisisDoorsSnapshot() { }
    static SemanticValue extract(SemanticValue source) throws IOException {
        SemanticValue platform = AppearanceSnapshots.field(source, "platform");
        SemanticValue version = AppearanceSnapshots.field(source, "game_version");
        if (platform == null || version == null || !"forge".equals(platform.text()) || !"1.7.10".equals(version.text())) return null;
        SemanticValue data = AppearanceSnapshots.field(source, "data");
        NBTTagCompound tag;
        if(data==null)tag=new NBTTagCompound();
        else {
        SemanticValue format = AppearanceSnapshots.field(data, "data_type"), encoding = AppearanceSnapshots.field(data, "encoding");
        SemanticValue raw = AppearanceSnapshots.field(data, "raw");
        if (format == null || encoding == null || raw == null || raw.type != SemanticValue.Type.BYTES
            || !NbtSnapshot.DATA_TYPE.equals(format.text()) || !NbtSnapshot.ENCODING.equals(encoding.text()))
            throw new IOException("MalisisDoors 外观来源不是受支持的独立 NBT");
        byte[] selected = SourceAppearanceFields.select(raw.bytes(), FIELDS);
        tag = NbtSnapshot.decode(selected);
        }
        if (tag.hasKey("multiBlock", 10)) {
            NBTTagCompound mb = tag.getCompoundTag("multiBlock");
            tag.setInteger("mbOffsetX", Math.subtractExact(mb.getInteger("x"), tag.getInteger("x")));
            tag.setInteger("mbOffsetY", Math.subtractExact(mb.getInteger("y"), tag.getInteger("y")));
            tag.setInteger("mbOffsetZ", Math.subtractExact(mb.getInteger("z"), tag.getInteger("z")));
            tag.setInteger("mbDirection", mb.getInteger("direction"));
            for (String key : new String[] { "minX", "minY", "minZ", "maxX", "maxY", "maxZ" })
                tag.setDouble("mb" + Character.toUpperCase(key.charAt(0)) + key.substring(1), mb.getDouble(key));
        }
        java.util.List<SemanticValue> neighbors = new java.util.ArrayList<>();
        SemanticValue identity=AppearanceSnapshots.field(source,"identity");
        if(identity!=null&&"malisisdoors:garage_door".equals(identity.text())){neighbor(neighbors,0,-1,0);neighbor(neighbors,0,1,0);}

        if (tag.hasKey("mbOffsetX")) neighbor(neighbors, tag.getInteger("mbOffsetX"), tag.getInteger("mbOffsetY"), tag.getInteger("mbOffsetZ"));
        if (tag.getBoolean("mainBlockSet")) neighbor(neighbors,
            Math.subtractExact(tag.getInteger("mainBlockX"), tag.getInteger("x")),
            Math.subtractExact(tag.getInteger("mainBlockY"), tag.getInteger("y")),
            Math.subtractExact(tag.getInteger("mainBlockZ"), tag.getInteger("z")));
        SemanticValue rawData = NbtSnapshot.raw(NbtSnapshot.encode(tag));
        java.util.List<SemanticValue.Property> fields = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, SemanticValue> field : rawData.propertyValues().entrySet())
            fields.add(SemanticValue.property(field.getKey(), field.getValue()));
        fields.add(SemanticValue.property("relative_neighbors", SemanticValue.list(neighbors)));
        return SemanticValue.properties(fields.toArray(new SemanticValue.Property[0]));
    }
    private static void neighbor(java.util.List<SemanticValue> neighbors, int x, int y, int z) {
        if (x == 0 && y == 0 && z == 0) return;
        neighbors.add(SemanticValue.list(java.util.Arrays.asList(SemanticValue.longValue(x), SemanticValue.longValue(y), SemanticValue.longValue(z))));
    }
    /** 外观只持有白名单资料；嵌套材质与绝对链接的完整解释由复原适配器承担。 */
    static String transformProblem(String identity,SemanticValue snapshot) {
        if(snapshot==null)return null;
        NBTTagCompound fields=data(snapshot);
        if(fields.hasKey("BlockID")&&fields.getInteger("BlockID")!=0)
            return "复制方块的嵌套状态尚不能确定目标外观";
        // DoorDescriptor 的整型 block 保存门自身 ID；BigDoor 的同名字段保存独立材质。
        if(fields.hasKey("block")&&(MalisisDoorsContracts.source(identity).family
            ==MalisisDoorsContracts.Family.BIG_DOOR||!fields.hasKey("block",3)))
            return "门体材质包含独立方块状态，目标外观需要材质变换能力";
        for(String name:new String[]{"multiBlock","mainBlockSet","copiedTileEntity","frame","topMaterial","bottomMaterial","block1","block2"})
            if(fields.hasKey(name)&&(!"mainBlockSet".equals(name)||fields.getBoolean(name)))
                return "该外观包含嵌套姿态或多格链接，尚不能确定目标状态："+name;
        return null;
    }
    static NBTTagCompound data(SemanticValue snapshot) {
        if (snapshot == null) return new NBTTagCompound();
        SemanticValue raw = AppearanceSnapshots.field(snapshot, "raw");
        if (raw == null || raw.type != SemanticValue.Type.BYTES) throw new IllegalArgumentException("模组外观快照缺少独立字节");
        try { return NbtSnapshot.decode(raw.bytes()); }
        catch (IOException error) { throw new IllegalArgumentException("模组外观快照损坏", error); }
    }
}
