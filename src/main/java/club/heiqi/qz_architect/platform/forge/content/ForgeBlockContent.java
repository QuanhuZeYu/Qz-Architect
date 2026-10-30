package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsState;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 版本注册事实和来源字节在此解释。预览、材料与施工各持同一版本的纯语义结果。
 * 首次装配必须位于宿主内容注册完成之后；后续扩展用 register 发布新版本，在途快照保持固定。 */
public final class ForgeBlockContent implements ConstructionData.Interpreter {
    public interface Adapter extends ConstructionData.Interpreter {
        int encode(SemanticValue state);
        SemanticValue observe(int metadata,NBTTagCompound data);
        default long maximumStateBytes(){return maximumInterpretationBytes();}
    }
    private static final ContentRegistry<Adapter> LIVE=new ContentRegistry<>("block-content");
    private static final Set<String> NAMES=new LinkedHashSet<>();
    private static boolean installed;
    private final ContentRegistry<Adapter> registry;private final Set<String> names;
    private ForgeBlockContent(ContentRegistry<Adapter> registry,Set<String> names){this.registry=registry;this.names=Collections.unmodifiableSet(new LinkedHashSet<>(names));}
    public static synchronized void register(String identity,String provider,String replaces,Adapter adapter){
        install();LIVE.register(identity,provider,replaces,adapter);NAMES.add(identity);
    }
    public static synchronized long currentRevision(){install();return LIVE.revision();}
    public static synchronized ForgeBlockContent snapshot(){install();return new ForgeBlockContent(LIVE.snapshot(),NAMES);}
    public long revision(){return registry.revision();}
    public long maximumStateBytes(){long maximum=0;for(String identity:names)maximum=Math.max(maximum,registry.find(identity).maximumStateBytes());return maximum;}
    public Set<String> identities(){return names;}
    public boolean supports(ContentRecord record){String identity=identity(record);return identity!=null&&registry.find(identity)!=null;}
    public ContentRegistry<ConstructionData.Capability> construction(SpatialTransform transform){return VanillaConstruction.registry(this,names,transform);}
    private static void install(){
        if(installed)return;installed=true;
        Map<Integer,String> items=new LinkedHashMap<>();
        for(Object value:Item.itemRegistry){Item item=(Item)value;String identity=(String)Item.itemRegistry.getNameForObject(item);if(identity!=null)items.put(Item.getIdFromItem(item),identity);}
        items=Collections.unmodifiableMap(items);
        Map<String,club.heiqi.qz_architect.core.material.MaterialDemand.Row> malisisItems=MalisisDoorsMaterialItems.snapshot();
        for(String identity:VanillaSpatialContracts.identities().keySet()){
            Block block=registered(identity);if(block==null)continue;
            Definition definition=MalisisDoorsContracts.source(identity);
            boolean malisis=definition!=null&&block.getClass().getName().startsWith("net.malisis.doors.");
            add(new Builtin(identity,malisis?definition:null,block,items,malisisItems),"qz:vanilla");
        }
        for(Definition definition:MalisisDoorsContracts.definitions()){
            if(NAMES.contains(definition.identity))continue;Block block=registered(definition.identity);
            if(block!=null&&block.getClass().getName().startsWith("net.malisis.doors."))
                add(new Builtin(definition.identity,definition,block,items,malisisItems),"malisisdoors:content");
        }
    }
    private static void add(Builtin adapter,String provider){
        LIVE.register(adapter.identity,provider,null,adapter);NAMES.add(adapter.identity);
        Definition alias=MalisisDoorsContracts.source(adapter.identity);
        if(alias!=null&&!adapter.identity.equals(alias.contract)){
            LIVE.register(alias.contract,provider,null,adapter);NAMES.add(alias.contract);
        }
    }
    private static Block registered(String identity){Block block=(Block)Block.blockRegistry.getObject(identity);return block!=null&&identity.equals(Block.blockRegistry.getNameForObject(block))?block:null;}
    /** SOURCE 包装只在平台层打开；未知身份仍保留显式结果供有界诊断。 */
    public static String identity(ContentRecord record){
        if(record==null)return null;
        if(ContentRecord.ENTRY.equals(record.ref.partition))return record.contract;
        SemanticValue source=source(record);return source==null?null:text(source,"identity");
    }
    public static SemanticValue source(ContentRecord record){
        if(record==null||!"forge:block_source".equals(record.contract)&&!"forge:creative_block_source".equals(record.contract))return null;
        SemanticValue value=ContentRecord.ANNEX.equals(record.ref.partition)?field(record.value,"data"):record.value;
        return "forge".equals(text(value,"platform"))&&"1.7.10".equals(text(value,"game_version"))?value:null;
    }
    @Override public String sourceContract(ContentRecord record){String identity=identity(record);Adapter adapter=identity==null?null:registry.find(identity);return adapter==null?null:adapter.sourceContract(record);}
    @Override public Interpretation interpret(ContentRecord record,SpatialTransform transform)throws IOException{return interpret(record,null,transform);}
    @Override public Interpretation interpret(ContentRecord record,ContentRecord sourceContext,SpatialTransform transform)throws IOException{
        String identity=identity(record);Adapter adapter=identity==null?null:registry.find(identity);
        return adapter==null?new Interpretation(identity==null?record.contract:identity,null,false,Collections.emptyList(),Collections.emptyList(),"",null,false,"内容尚未注册共同解释能力"):adapter.interpret(record,sourceContext,transform);
    }
    public int encode(String identity,SemanticValue state){Adapter adapter=registry.find(identity);return adapter==null?-1:adapter.encode(state);}
    public SemanticValue observe(String identity,int metadata,TileEntity tile){
        Adapter adapter=registry.find(identity);if(adapter==null)return null;
        NBTTagCompound data=null;
        if(tile!=null&&(identity.equals("minecraft:flower_pot")||identity.equals("minecraft:skull")||identity.equals("minecraft:noteblock")||tile.getClass().getName().startsWith("net.malisis.doors."))){data=new NBTTagCompound();tile.writeToNBT(data);}
        return adapter.observe(metadata,data);
    }
    public int metadata(ContentRecord record)throws IOException{
        String identity=identity(record);Adapter adapter=identity==null?null:registry.find(identity);
        if(adapter instanceof Builtin)return ((Builtin)adapter).baseMetadata(record);
        if(adapter==null)return -1;Interpretation result=adapter.interpret(record,SpatialTransform.identity(1,1,1));return result.state==null?-1:adapter.encode(result.state);
    }
    /** 已提取的语义姿态可直接复用，预览缓存无需再携带来源NBT。 */
    public Interpretation transform(Interpretation source,SpatialTransform transform)throws IOException{
        if(source.state==null)return source;
        Adapter adapter=registry.find(source.identity);
        if(adapter instanceof Builtin)return ((Builtin)adapter).transformed(source,transform);
        if(adapter==null)return source;
        return adapter.interpret(new ContentRecord(new club.heiqi.qz_architect.core.content.RecordRef(ContentRecord.ENTRY,0),source.identity,source.state),transform);
    }
    public String installationIdentity(ContentRecord record){String identity=identity(record);Adapter adapter=identity==null?null:registry.find(identity);return adapter instanceof Builtin?((Builtin)adapter).identity:identity;}
    private static final class Builtin implements Adapter {
        final String identity;final Definition definition;final boolean[] tiles=new boolean[16];
        final VanillaMaterialItems.Installation[] costs=new VanillaMaterialItems.Installation[16];
        final Map<Integer,String> itemNames;final NBTTagCompound defaults;
        Builtin(String identity,Definition definition,Block block,Map<Integer,String> itemNames,Map<String,club.heiqi.qz_architect.core.material.MaterialDemand.Row> malisisItems){
            this.identity=identity;this.definition=definition;this.itemNames=itemNames;this.defaults=doorDefaults(block);
            for(int metadata=0;metadata<16;metadata++){
                tiles[metadata]=block.hasTileEntity(metadata);
                if(definition==null)costs[metadata]=VanillaMaterialItems.installation(identity,metadata);
                else {
                    club.heiqi.qz_architect.core.material.MaterialDemand.Row item=malisisItems.get(definition.contract);
                    boolean upper=definition.family==Family.DOOR&&(metadata&8)!=0;
                    List<Material> materials=item==null||upper?Collections.emptyList():Collections.singletonList(new Material(item.identity,item.damage,item.count));
                    boolean simple=definition.family==Family.DOOR||definition.family==Family.TRAPDOOR||definition.family==Family.FENCE_GATE||definition.family==Family.LADDER||definition.family==Family.SENSOR||definition.family==Family.FACTORY||definition.family==Family.MIXER;
                    costs[metadata]=new VanillaMaterialItems.Installation(materials,Collections.emptyList(),definition.family==Family.COLLISION,
                        simple?(item==null?"模组安装物品尚未注册":null):"该模组状态包含独立材质或多格链接，需要所属内容安装能力");
                }
            }
        }
        private SemanticValue decode(int metadata){
            if(metadata<0||metadata>=16)return null;
            SemanticValue state=definition==null?ForgeVanillaStateCodec.decodeSpatial(identity,metadata):MalisisDoorsStateCodec.decode(identity,metadata);
            return state==null?SemanticValue.properties(SemanticValue.property("variant",SemanticValue.intValue(metadata)),SemanticValue.property("up",SemanticValue.text("up"))):state;
        }
        private int baseMetadata(ContentRecord record){
            if(ContentRecord.ENTRY.equals(record.ref.partition)){
                Definition alias=MalisisDoorsContracts.contract(record.contract);
                if(definition==null&&alias!=null&&identity.equals(alias.identity)){
                    SemanticValue value=record.value;
                    if(VanillaSpatialContracts.kind(identity)!=VanillaSpatialContracts.Kind.TRAPDOOR)value=with(value,"up",SemanticValue.text("up"));
                    if(VanillaSpatialContracts.kind(identity)==VanillaSpatialContracts.Kind.FOUR_WAY||"upper".equals(VanillaBlockState.text(value,"role")))value=with(value,"variant",SemanticValue.intValue(0));
                    return ForgeVanillaStateCodec.encodeSpatial(identity,value);
                }
                int result=definition==null?ForgeVanillaStateCodec.encode(record):MalisisDoorsStateCodec.encode(definition.contract,record.value);
                return result>=0?result:definition==null?ForgeVanillaStateCodec.encodeSpatial(identity,record.value):-1;
            }
            SemanticValue source=source(record),number=field(source,"metadata");return number!=null&&number.type==SemanticValue.Type.INT&&number.bits()>=0&&number.bits()<16?(int)number.bits():-1;
        }
        @Override public String sourceContract(ContentRecord record){
            boolean configured=identity.equals("minecraft:flower_pot")||identity.equals("minecraft:skull")||identity.equals("minecraft:noteblock")
                ||definition!=null&&(definition.family==Family.DOOR||definition.family==Family.TRAPDOOR||definition.family==Family.FENCE_GATE);
            return configured&&ContentRecord.ENTRY.equals(record.ref.partition)?"forge:creative_block_source":null;
        }
        @Override public Interpretation interpret(ContentRecord record,SpatialTransform transform)throws IOException{return interpret(record,null,transform);}
        @Override public Interpretation interpret(ContentRecord record,ContentRecord sourceContext,SpatialTransform transform)throws IOException{
            if(sourceContext!=null&&!identity.equals(text(source(sourceContext),"identity")))throw new IOException("共同内容来源身份与正式主体不一致");
            int metadata=baseMetadata(record);SemanticValue state=metadata<0?null:decode(metadata);
            if(state==null)return new Interpretation(identity,null,false,Collections.emptyList(),Collections.emptyList(),"",null,false,"来源状态不能由该版本解释");
            NBTTagCompound data=tag(sourceContext==null?record:sourceContext);state=extras(state,data);
            int[] companion=definition==null?VanillaSpatialState.companionOffset(identity,state):MalisisDoorsState.companionOffset(definition.contract,state);
            String role=VanillaBlockState.text(state,"role");
            SemanticValue target=targetState(state,transform);
            VanillaMaterialItems.Installation cost=costs[metadata];List<Material> materials=new ArrayList<>(cost.materials);String problem=cost.problem;
            if(identity.equals("minecraft:skull")){materials.clear();materials.add(new Material("minecraft:skull",integer(state,"skull_type",0),1));}
            if(identity.equals("minecraft:flower_pot")){
                String item=text(state,"pot_item");
                if(item!=null&&!item.isEmpty()&&itemNames.containsValue(item))materials.add(new Material(item,integer(state,"pot_damage",0),1));
                if(item==null||!item.isEmpty()&&!itemNames.containsValue(item))problem="花盆内容物缺少可确认的物品身份";
            }
            boolean expressible=target!=null&&encode(target)>=0;
            if(!expressible)problem="目标姿态不能由当前平台表达";
            if(data!=null&&(data.getBoolean("movement__unavailable")||data.getBoolean("Item__unavailable"))){expressible=false;problem="安装字段超过当前共同解释的文本上限，保留来源外观";}
            return new Interpretation(identity,expressible?target:null,tiles[metadata],materials,cost.returned,role,companion,cost.dependent,problem);
        }
        private SemanticValue targetState(SemanticValue state,SpatialTransform transform){
            SemanticValue target=definition==null?VanillaSpatialState.transform(state,transform):MalisisDoorsState.transform(definition.contract,state,transform);
            if(identity.equals("minecraft:skull")&&integer(state,"skull_rotation",-1)>=0){
                SemanticValue heading=VanillaSpatialState.transform(SemanticValue.properties(SemanticValue.property("heading_half_degrees",SemanticValue.intValue(integer(state,"skull_rotation",0)*45))),transform);
                if(heading==null)target=null;else target=with(target,"skull_rotation",SemanticValue.intValue((int)(heading.propertyValues().get("heading_half_degrees").bits()/45)));
            }
            return target;
        }
        Interpretation transformed(Interpretation source,SpatialTransform transform){
            SemanticValue target=targetState(source.state,transform);String problem=source.problem;
            if(target==null||encode(target)<0)problem="目标姿态不能由当前平台表达";
            return new Interpretation(identity,target,source.tileEntity,source.materials,source.returned,source.role,
                source.hasCompanion?new int[]{source.companionX,source.companionY,source.companionZ}:null,source.dependent,problem);
        }
        @Override public int encode(SemanticValue state){
            if(state==null||state.type!=SemanticValue.Type.PROPERTIES)return -1;
            List<SemanticValue.Property> fields=new ArrayList<>();
            for(Map.Entry<String,SemanticValue> entry:state.propertyValues().entrySet())if(!entry.getKey().startsWith("pot_")&&!entry.getKey().startsWith("skull_")&&!entry.getKey().startsWith("door_")&&!entry.getKey().equals("note"))fields.add(SemanticValue.property(entry.getKey(),entry.getValue()));
            SemanticValue base=SemanticValue.properties(fields.toArray(new SemanticValue.Property[0]));
            int encoded=definition==null?ForgeVanillaStateCodec.encodeSpatial(identity,base):MalisisDoorsStateCodec.encode(definition.contract,base);
            if(encoded>=0)return encoded;
            for(int metadata=0;metadata<16;metadata++)if(base.equals(decode(metadata)))return metadata;return -1;
        }
        @Override public SemanticValue observe(int metadata,NBTTagCompound data){SemanticValue state=decode(metadata);return state==null?null:extras(state,data);}
        @Override public long maximumStateBytes(){
            NBTTagCompound largest=new NBTTagCompound();String item="";for(String name:itemNames.values())if(name.length()>item.length())item=name;
            largest.setString("Item",item);char[] text=new char[128];java.util.Arrays.fill(text,'x');largest.setString("movement",new String(text));
            long bytes=0;for(int metadata=0;metadata<16;metadata++){SemanticValue state=observe(metadata,largest);if(state!=null)bytes=Math.max(bytes,state.memoryBytes());state=observe(metadata,null);if(state!=null)bytes=Math.max(bytes,state.memoryBytes());}return bytes;
        }
        private SemanticValue extras(SemanticValue state,NBTTagCompound data){
            if(identity.equals("minecraft:flower_pot")){
                String item="";int damage=0;
                if(data!=null){int id=data.getInteger("Item");item=data.hasKey("Item",8)?data.getString("Item"):id==0?"":itemNames.get(id);damage=data.getInteger("Data");}
                state=with(state,"pot_item",SemanticValue.text(item==null?"?":item));state=with(state,"pot_damage",SemanticValue.intValue(damage));
            }else if(identity.equals("minecraft:skull")){
                state=with(state,"skull_type",SemanticValue.intValue(data==null?0:data.getByte("SkullType")&255));
                state=with(state,"skull_rotation",SemanticValue.intValue(data==null?0:data.getByte("Rot")&15));
            }else if(identity.equals("minecraft:noteblock"))state=with(state,"note",SemanticValue.intValue(data==null?0:data.getByte("note")&255));
            if(definition!=null&&(definition.family==Family.DOOR||definition.family==Family.TRAPDOOR||definition.family==Family.FENCE_GATE)&&!"upper".equals(VanillaBlockState.text(state,"role"))){
                NBTTagCompound selected=data==null?defaults:data;
                state=with(state,"door_centered",SemanticValue.bool(selected.getBoolean("centered")));
                String movement=selected.hasKey("movement",8)?selected.getString("movement"):defaults.getString("movement");
                if(!movement.isEmpty()&&movement.length()<=128)state=with(state,"door_movement",SemanticValue.text(movement));
                int opening=selected.hasKey("openingTime",3)?selected.getInteger("openingTime"):defaults.getInteger("openingTime");
                state=with(state,"door_opening_time",SemanticValue.intValue(opening));
            }
            return state;
        }
    }
    private static NBTTagCompound tag(ContentRecord record)throws IOException{
        SemanticValue value=source(record),data=field(value,"data");if(data==null)return null;
        SemanticValue raw=field(data,"raw");
        if(!NbtSnapshot.DATA_TYPE.equals(text(data,"data_type"))||!NbtSnapshot.ENCODING.equals(text(data,"encoding"))||raw==null||raw.type!=SemanticValue.Type.BYTES)throw new IOException("内容来源NBT包装无效");
        return NbtSnapshot.decode(ForgeSourceFields.selectScalars(raw.bytes(),new String[]{"SkullType","Rot","Item","Data","note","centered","movement","openingTime"}));
    }
    private static NBTTagCompound doorDefaults(Block block){
        NBTTagCompound result=new NBTTagCompound();if(!block.getClass().getName().startsWith("net.malisis.doors."))return result;
        try{Object descriptor=block.getClass().getMethod("getDescriptor").invoke(block);if(descriptor!=null)descriptor.getClass().getMethod("writeNBT",NBTTagCompound.class).invoke(descriptor,result);}
        catch(NoSuchMethodException ignored){/* 非普通门的默认配置由自身安装能力解释。 */}
        catch(IllegalAccessException|InvocationTargetException error){throw new IllegalStateException("读取模组门默认描述符失败",error);}
        return result;
    }
    static SemanticValue field(SemanticValue value,String key){return value!=null&&value.type==SemanticValue.Type.PROPERTIES?value.propertyValues().get(key):null;}
    static String text(SemanticValue value,String key){SemanticValue field=field(value,key);return field!=null&&field.type==SemanticValue.Type.TEXT?field.text():null;}
    static int integer(SemanticValue value,String key,int fallback){SemanticValue field=field(value,key);return field!=null&&(field.type==SemanticValue.Type.INT||field.type==SemanticValue.Type.BYTE)?(int)field.bits():fallback;}
    static SemanticValue with(SemanticValue state,String name,SemanticValue value){
        if(state==null)return null;Map<String,SemanticValue> fields=new java.util.TreeMap<>(state.propertyValues());fields.put(name,value);
        List<SemanticValue.Property> result=new ArrayList<>();for(Map.Entry<String,SemanticValue> field:fields.entrySet())result.add(SemanticValue.property(field.getKey(),field.getValue()));return SemanticValue.properties(result.toArray(new SemanticValue.Property[0]));
    }
}
