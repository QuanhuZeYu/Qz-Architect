package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockRailBase;
import net.minecraft.block.BlockRotatedPillar;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;

/** 复用本仓昨日模型家族；只产出单格局部四边形，绘制始终交给自有 backend。
 * 来源记录的解释仅赋予外观能力，不成为正式语义、建造或转换能力。 */
public final class VanillaBlockAppearance {
    private static final float GHOST_ALPHA=1.0F;
    private static final Set<String> FULL=new HashSet<>(Arrays.asList(VanillaContracts.FULL_BLOCKS));
    private static final Set<String> STAIRS=new HashSet<>(Arrays.asList(VanillaContracts.STAIRS));
    public interface Renderer {
        AppearanceMesh compile(PreviewPart part,PreviewPart.Cell cell,boolean terrain);
    }
    private final club.heiqi.qz_architect.core.content.ContentRegistry<Renderer> registry=
        new club.heiqi.qz_architect.core.content.ContentRegistry<>("appearance");
    public VanillaBlockAppearance(){
        // 平台已完成方块注册后装配当前原版身份；第三方经同一入口显式注册或替换。
        for(Object key:Block.blockRegistry.getKeys()){
            String identity=key.toString();
            if(identity.startsWith("minecraft:"))registry.register(identity,"qz:vanilla",null,this::vanilla);
        }
    }
    public club.heiqi.qz_architect.core.content.ContentRegistry<Renderer> registry(){return registry;}
    private static boolean texturesInstalled;
    private static final TextureEvents TEXTURES=new TextureEvents();

    /** 客户端初始化调用一次；必须先于下一轮方块图集 stitch。每轮新 sprite 替换旧 UV。 */
    public static synchronized void installTextures(){
        if(texturesInstalled)return;
        MinecraftForge.EVENT_BUS.register(TEXTURES);texturesInstalled=true;
    }
    public static final class TextureEvents {
        @SubscribeEvent public void before(TextureStitchEvent.Pre event){VanillaGhostTextures.register(event.map);}
    }
    /** 只在客户端线程执行：历史模型短暂调整共享 Block bounds，并在 finally 中恢复。 */
    public AppearanceMesh compile(PreviewPart part,PreviewPart.Cell cell,boolean terrain){
        String identity=cell.record.contract;
        if(!ContentRecord.ENTRY.equals(cell.record.ref.partition)){
            SemanticValue value=source(cell.record);if(value==null)return null;
            identity=text(value,"identity");
        }
        Renderer renderer=registry.find(identity);
        return renderer==null?null:renderer.compile(part,cell,terrain);
    }
    private AppearanceMesh vanilla(PreviewPart part,PreviewPart.Cell cell,boolean terrain){
        BlockAccess access=new BlockAccess(part,terrain);
        BlockAccess.State state=access.resolve(cell.record);
        if(state==null)return null;
        AppearanceMesh.Builder output=AppearanceMesh.builder();
        if(state.block==Blocks.air)return output.build();
        ModelContext context=new ModelContext(cell.x,cell.y,cell.z);
        if(!appendModel(context,output,access,state.block,state.metadata))return null;
        return output.build();
    }
    public boolean opaque(ContentRecord record){
        BlockAccess.State state=state(record);
        return state!=null&&state.block!=Blocks.air&&state.block.isOpaqueCube()&&state.block.renderAsNormalBlock();
    }
    static SemanticValue property(SemanticValue value,String key){return value!=null&&value.type==SemanticValue.Type.PROPERTIES?value.propertyValues().get(key):null;}
    private static String text(SemanticValue value,String key){SemanticValue field=property(value,key);return field!=null&&field.type==SemanticValue.Type.TEXT?field.text():null;}
    private static SemanticValue source(ContentRecord record){
        if(record==null||!"forge:block_source".equals(record.contract))return null;
        SemanticValue value=ContentRecord.ANNEX.equals(record.ref.partition)?property(record.value,"data"):record.value;
        return "forge".equals(text(value,"platform"))&&"1.7.10".equals(text(value,"game_version"))?value:null;
    }
    static BlockAccess.State state(ContentRecord record){
        if(record==null)return null;
        String identity;int metadata=0;
        if(ContentRecord.ENTRY.equals(record.ref.partition)){
            identity=record.contract;
            if(record.value.type!=SemanticValue.Type.PROPERTIES)return null;
            if(STAIRS.contains(identity)){
                String facing=text(record.value,"facing"),half=text(record.value,"half");
                metadata=direction(facing,new int[]{3,2,1,0});
                if(metadata<0||!("top".equals(half)||"bottom".equals(half)))return null;
                if("top".equals(half))metadata|=4;
            }else if(VanillaContracts.CHEST.equals(identity)||"minecraft:trapped_chest".equals(identity)){
                metadata=direction(text(record.value,"facing"),new int[]{2,3,4,5});if(metadata<0)return null;
            }else if(VanillaContracts.BED.equals(identity)){
                metadata=direction(text(record.value,"facing"),new int[]{2,0,1,3});
                String role=text(record.value,"role");SemanticValue occupied=property(record.value,"occupied");
                if(metadata<0||!("head".equals(role)||"foot".equals(role))||occupied==null||occupied.type!=SemanticValue.Type.BOOLEAN)return null;
                if("head".equals(role))metadata|=8;if(occupied.bits()!=0)metadata|=4;
            }else if(!FULL.contains(identity)||!record.value.propertyValues().isEmpty())return null;
        }else{
            SemanticValue value=source(record);if(value==null)return null;
            identity=text(value,"identity");SemanticValue m=property(value,"metadata");
            if(m==null||m.type!=SemanticValue.Type.INT||m.bits()<0||m.bits()>15)return null;
            metadata=(int)m.bits();
        }
        if(identity==null||!identity.startsWith("minecraft:"))return null;
        Block block=Block.getBlockFromName(identity);
        if(block==null||block==Blocks.air&&!"minecraft:air".equals(identity))return null;
        return new BlockAccess.State(block,metadata);
    }
    private static int direction(String value,int[] metadata){
        if("north".equals(value))return metadata[0];if("south".equals(value))return metadata[1];
        if("west".equals(value))return metadata[2];if("east".equals(value))return metadata[3];return -1;
    }
    /** 后台只提取白名单标量，返回值不持有原始 NBT 或实体实例；附件先拆实际 data 包装。 */
    public static SemanticValue snapshot(ContentRecord record)throws IOException{
        SemanticValue value=source(record);if(value==null)return null;
        String identity=text(value,"identity");String expected;String[] bytes;String[] ints;String[] floats;
        if("minecraft:skull".equals(identity)){expected="Skull";bytes=new String[]{"SkullType","Rot"};ints=new String[0];floats=new String[0];}
        else if("minecraft:piston_extension".equals(identity)){expected="Piston";bytes=new String[]{"extending"};ints=new String[]{"blockId","blockData","facing"};floats=new String[]{"progress"};}
        else if("minecraft:flower_pot".equals(identity)){expected="FlowerPot";bytes=new String[0];ints=new String[]{"Item","Data"};floats=new String[0];}
        else if("minecraft:powered_comparator".equals(identity)||"minecraft:unpowered_comparator".equals(identity)){expected="Comparator";bytes=new String[0];ints=new String[]{"OutputSignal"};floats=new String[0];}
        else return null;
        SemanticValue data=property(value,"data");
        if(!NbtSnapshot.DATA_TYPE.equals(text(data,"data_type"))||!NbtSnapshot.ENCODING.equals(text(data,"encoding")))return null;
        SemanticValue raw=property(data,"raw");if(raw==null||raw.type!=SemanticValue.Type.BYTES)return null;
        return SourceAppearanceFields.read(raw.bytes(),expected,bytes,ints,floats);
    }

    boolean appendModel(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block, int metadata) {
        VanillaTileGhostModels.Model tile = VanillaTileGhostModels.select(block);
        if (tile != null) return tile.append(context, output, access, block, metadata, new CarriedGhostModel(this, access));
        VanillaNaturalGhostModels.Model natural = VanillaNaturalGhostModels.select(block);
        if (natural != null) return natural.append(context, output, access, block, metadata);
        VanillaRedstoneGhostModels.Model redstone = VanillaRedstoneGhostModels.select(block);
        if (redstone != null) return redstone.append(context, output, access, block, metadata);
        VanillaUtilityGhostModels.Model utility = VanillaUtilityGhostModels.select(block);
        if (utility != null) return utility.append(context, output, access, block, metadata);
        VanillaConnectedGhostModels.Model connected = VanillaConnectedGhostModels.select(block);
        if (connected != null) return connected.append(context, output, access, block);
        VanillaMechanicalGhostModels.Model mechanical = VanillaMechanicalGhostModels.select(block);
        if (mechanical != null) return mechanical.append(context, output, access, block, metadata);
        VanillaShapedGhostModels.Model shaped = VanillaShapedGhostModels.select(block);
        if (shaped != null) return shaped.append(context, output, access, block);
        int type = block.getRenderType();
        switch (type) {
            case 0: return VanillaCuboidGhostModel.append(context, output, access, block);
            case 1: return appendCrossedSquares(context, access, output, block, metadata);
            case 2: return appendTorch(context, output, block, metadata);
            case 8: return appendLadder(context, output, block, metadata);
            case 9:
                if (block instanceof BlockRailBase) return appendRail(context, access, output, (BlockRailBase) block, metadata);
                break;
            case 31:
                if (block instanceof BlockRotatedPillar) return VanillaCuboidGhostModel.appendPillar(context, output, access, (BlockRotatedPillar) block, metadata);
                break;
            case 40:
                if (block instanceof BlockDoublePlant) return appendDoublePlant(context, access, output, (BlockDoublePlant) block, metadata);
                break;
            default: break;
        }
        return false;
    }

    private boolean appendCrossedSquares(
        ModelContext context, BlockAccess access,
        AppearanceMesh.Builder output,
        Block block,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        IIcon icon = block.getIcon(0, metadata);
        if (icon == null) {
            return false;
        }
        int color = block.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (Minecraft.getMinecraft().gameSettings.anaglyph) {
            float anaglyphRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float anaglyphGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float anaglyphBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = anaglyphRed;
            green = anaglyphGreen;
            blue = anaglyphBlue;
        }
        double offsetX = 0.0D;
        double offsetY = 0.0D;
        double offsetZ = 0.0D;
        if (block == Blocks.tallgrass) {
            long random = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
            random = random * random * 42317861L + random * 11L;
            offsetX = ((double) ((float) (random >> 16 & 15L) / 15.0F) - 0.5D) * 0.5D;
            offsetY = ((double) ((float) (random >> 20 & 15L) / 15.0F) - 1.0D) * 0.2D;
            offsetZ = ((double) ((float) (random >> 24 & 15L) / 15.0F) - 0.5D) * 0.5D;
        }
        appendCrossedQuads(
            output,
            icon,
            (0) + offsetX,
            (0) + offsetY,
            (0) + offsetZ,
            red,
            green,
            blue);
        return true;
    }

    private static boolean appendLadder(
        ModelContext context,
        AppearanceMesh.Builder output,
        Block block,
        int metadata) {
        if (metadata < 2 || metadata > 5) return false;
        IIcon icon = block.getBlockTextureFromSide(0);
        if (icon == null) return false;
        double x = 0L;
        double y = 0L;
        double z = 0L;
        return appendLadderGeometry(output, icon, x, y, z, metadata);
    }

    static boolean appendLadderGeometry(
        AppearanceMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int metadata) {
        if (metadata < 2 || metadata > 5 || icon == null) return false;
        double inset = 0.05000000074505806D;
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        if (metadata == 5) {
            vertex(output, x + inset, y + 1.0D, z + 1.0D, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y, z + 1.0D, minU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y, z, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y + 1.0D, z, maxU, minV, 1.0F, 1.0F, 1.0F);
        } else if (metadata == 4) {
            vertex(output, x + 1.0D - inset, y, z + 1.0D, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y + 1.0D, z + 1.0D, maxU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y + 1.0D, z, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y, z, minU, maxV, 1.0F, 1.0F, 1.0F);
        } else if (metadata == 3) {
            vertex(output, x + 1.0D, y, z + inset, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D, y + 1.0D, z + inset, maxU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y + 1.0D, z + inset, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y, z + inset, minU, maxV, 1.0F, 1.0F, 1.0F);
        } else {
            vertex(output, x + 1.0D, y + 1.0D, z + 1.0D - inset, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D, y, z + 1.0D - inset, minU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y, z + 1.0D - inset, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y + 1.0D, z + 1.0D - inset, maxU, minV, 1.0F, 1.0F, 1.0F);
        }
        return true;
    }

    private boolean appendRail(
        ModelContext context, BlockAccess access,
        AppearanceMesh.Builder output,
        BlockRailBase rail,
        int metadata) {
        IIcon icon = rail.getIcon(0, metadata);
        if (icon == null) return false;
        int blockX = Math.toIntExact(context.getLocalX());
        int blockY = Math.toIntExact(context.getLocalY());
        int blockZ = Math.toIntExact(context.getLocalZ());
        int shape = rail.getBasicRailMetadata(access, null, blockX, blockY, blockZ);
        if (shape < 0 || shape > (rail.isFlexibleRail(access, blockX, blockY, blockZ) ? 9 : 5)) return false;
        double x = 0L;
        double y = 0L;
        double z = 0L;
        return appendRailGeometry(output, icon, x, y, z, shape);
    }

    static boolean appendRailGeometry(
        AppearanceMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int shape) {
        if (shape < 0 || shape > 9 || icon == null) return false;
        double[] px = { x + 1.0D, x + 1.0D, x, x };
        double[] pz = { z, z + 1.0D, z + 1.0D, z };
        double[] py = { y + 0.0625D, y + 0.0625D, y + 0.0625D, y + 0.0625D };
        if (shape == 1 || shape == 2 || shape == 3 || shape == 7) {
            px = new double[] { x + 1.0D, x, x, x + 1.0D };
            pz = new double[] { z + 1.0D, z + 1.0D, z, z };
        } else if (shape == 8) {
            px = new double[] { x, x, x + 1.0D, x + 1.0D };
            pz = new double[] { z + 1.0D, z, z, z + 1.0D };
        } else if (shape == 9) {
            px = new double[] { x, x + 1.0D, x + 1.0D, x };
            pz = new double[] { z, z, z + 1.0D, z + 1.0D };
        }
        if (shape == 2 || shape == 4) {
            py[0] += 1.0D;
            py[3] += 1.0D;
        } else if (shape == 3 || shape == 5) {
            py[1] += 1.0D;
            py[2] += 1.0D;
        }
        float[] u = { icon.getMaxU(), icon.getMaxU(), icon.getMinU(), icon.getMinU() };
        float[] v = { icon.getMinV(), icon.getMaxV(), icon.getMaxV(), icon.getMinV() };
        for (int index = 0; index < 4; index++) {
            vertex(output, px[index], py[index], pz[index], u[index], v[index], 1.0F, 1.0F, 1.0F);
        }
        for (int index = 3; index >= 0; index--) {
            vertex(output, px[index], py[index], pz[index], u[index], v[index], 1.0F, 1.0F, 1.0F);
        }
        return true;
    }

    private static boolean appendTorch(
        ModelContext context,
        AppearanceMesh.Builder output,
        Block block,
        int metadata) {
        IIcon icon = block.getIcon(0, 0);
        if (icon == null) return false;
        double x = 0L;
        double y = 0L;
        double z = 0L;
        return appendTorchGeometry(output, icon, x, y, z, metadata);
    }

    static boolean appendTorchGeometry(
        AppearanceMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int metadata) {
        if (icon == null) return false;
        double lean = 0.4000000059604645D;
        double inset = 0.5D - lean;
        double lift = 0.20000000298023224D;
        if (metadata == 1) return appendTorchAtAngle(output, icon, x - inset, y + lift, z, -lean, 0.0D);
        if (metadata == 2) return appendTorchAtAngle(output, icon, x + inset, y + lift, z, lean, 0.0D);
        if (metadata == 3) return appendTorchAtAngle(output, icon, x, y + lift, z - inset, 0.0D, -lean);
        if (metadata == 4) return appendTorchAtAngle(output, icon, x, y + lift, z + inset, 0.0D, lean);
        return appendTorchAtAngle(output, icon, x, y, z, 0.0D, 0.0D);
    }

    static boolean appendTorchAtAngle(
        AppearanceMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        double leanX,
        double leanZ) {
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        float topMinU = icon.getInterpolatedU(7.0D);
        float topMinV = icon.getInterpolatedV(6.0D);
        float topMaxU = icon.getInterpolatedU(9.0D);
        float topMaxV = icon.getInterpolatedV(8.0D);
        float bottomMinU = icon.getInterpolatedU(7.0D);
        float bottomMinV = icon.getInterpolatedV(13.0D);
        float bottomMaxU = icon.getInterpolatedU(9.0D);
        float bottomMaxV = icon.getInterpolatedV(15.0D);
        x += 0.5D;
        z += 0.5D;
        double minX = x - 0.5D;
        double maxX = x + 0.5D;
        double minZ = z - 0.5D;
        double maxZ = z + 0.5D;
        double radius = 0.0625D;
        double top = 0.625D;
        vertex(output, x + leanX * (1.0D - top) - radius, y + top, z + leanZ * (1.0D - top) - radius,
            topMinU, topMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) - radius, y + top, z + leanZ * (1.0D - top) + radius,
            topMinU, topMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) + radius, y + top, z + leanZ * (1.0D - top) + radius,
            topMaxU, topMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) + radius, y + top, z + leanZ * (1.0D - top) - radius,
            topMaxU, topMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius + leanX, y, z - radius + leanZ,
            bottomMaxU, bottomMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius + leanX, y, z + radius + leanZ,
            bottomMaxU, bottomMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, z + radius + leanZ,
            bottomMinU, bottomMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, z - radius + leanZ,
            bottomMinU, bottomMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius, y + 1.0D, minZ, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, minZ + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, maxZ + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius, y + 1.0D, maxZ, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius, y + 1.0D, maxZ, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX + radius, y, maxZ + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX + radius, y, minZ + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius, y + 1.0D, minZ, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX, y + 1.0D, z + radius, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX + leanX, y, z + radius + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX + leanX, y, z + radius + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX, y + 1.0D, z + radius, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX, y + 1.0D, z - radius, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX + leanX, y, z - radius + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX + leanX, y, z - radius + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX, y + 1.0D, z - radius, maxU, minV, 1.0F, 1.0F, 1.0F);
        return true;
    }

    private static void appendCrossedQuads(
        AppearanceMesh.Builder out,
        IIcon icon,
        double x,
        double y,
        double z,
        float red,
        float green,
        float blue) {
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        double minX = x + 0.05D;
        double maxX = x + 0.95D;
        double minZ = z + 0.05D;
        double maxZ = z + 0.95D;
        vertex(out, minX, y + 1.0D, minZ, minU, minV, red, green, blue);
        vertex(out, minX, y, minZ, minU, maxV, red, green, blue);
        vertex(out, maxX, y, maxZ, maxU, maxV, red, green, blue);
        vertex(out, maxX, y + 1.0D, maxZ, maxU, minV, red, green, blue);
        vertex(out, maxX, y + 1.0D, maxZ, minU, minV, red, green, blue);
        vertex(out, maxX, y, maxZ, minU, maxV, red, green, blue);
        vertex(out, minX, y, minZ, maxU, maxV, red, green, blue);
        vertex(out, minX, y + 1.0D, minZ, maxU, minV, red, green, blue);
        vertex(out, minX, y + 1.0D, maxZ, minU, minV, red, green, blue);
        vertex(out, minX, y, maxZ, minU, maxV, red, green, blue);
        vertex(out, maxX, y, minZ, maxU, maxV, red, green, blue);
        vertex(out, maxX, y + 1.0D, minZ, maxU, minV, red, green, blue);
        vertex(out, maxX, y + 1.0D, minZ, minU, minV, red, green, blue);
        vertex(out, maxX, y, minZ, minU, maxV, red, green, blue);
        vertex(out, minX, y, maxZ, maxU, maxV, red, green, blue);
        vertex(out, minX, y + 1.0D, maxZ, maxU, minV, red, green, blue);
    }

    private boolean appendDoublePlant(
        ModelContext context, BlockAccess access,
        AppearanceMesh.Builder output,
        BlockDoublePlant plant,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        boolean upper = BlockDoublePlant.func_149887_c(metadata);
        int type;
        if (upper) {
            if (access.getBlock(x, y - 1, z) != plant) {
                return false;
            }
            type = BlockDoublePlant.func_149890_d(access.getBlockMetadata(x, y - 1, z));
        } else {
            type = BlockDoublePlant.func_149890_d(metadata);
        }
        IIcon icon = plant.func_149888_a(upper, type);
        if (icon == null) {
            return false;
        }
        int color = plant.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (Minecraft.getMinecraft().gameSettings.anaglyph) {
            float anaglyphRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float anaglyphGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float anaglyphBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = anaglyphRed;
            green = anaglyphGreen;
            blue = anaglyphBlue;
        }
        long random = (long) (x * 3129871) ^ (long) z * 116129781L;
        random = random * random * 42317861L + random * 11L;
        double offsetX = ((double) ((float) (random >> 16 & 15L) / 15.0F) - 0.5D) * 0.3D;
        double offsetZ = ((double) ((float) (random >> 24 & 15L) / 15.0F) - 0.5D) * 0.3D;
        double cellX = (0) + offsetX;
        double cellY = 0;
        double cellZ = (0) + offsetZ;
        appendCrossedQuads(output, icon, cellX, cellY, cellZ, red, green, blue);
        if (upper && type == 0) {
            return appendSunflower(output, plant, random, cellX, cellY, cellZ, red, green, blue);
        }
        return true;
    }

    private static boolean appendSunflower(
        AppearanceMesh.Builder output,
        BlockDoublePlant plant,
        long random,
        double x,
        double y,
        double z,
        float red,
        float green,
        float blue) {
        if (plant.sunflowerIcons == null
            || plant.sunflowerIcons.length < 2
            || plant.sunflowerIcons[0] == null
            || plant.sunflowerIcons[1] == null) {
            return false;
        }
        double angle = Math.cos((double) random * 0.8D) * Math.PI * 0.1D;
        double cosine = Math.cos(angle);
        double sine = Math.sin(angle);
        double xTopLeft = 0.5D - 0.05D * cosine + 0.5D * sine;
        double zTopLeft = 0.5D - 0.5D * cosine - 0.05D * sine;
        double xTopRight = 0.5D - 0.05D * cosine - 0.5D * sine;
        double zTopRight = 0.5D + 0.5D * cosine - 0.05D * sine;
        double xBottomRight = 0.5D + 0.3D * cosine - 0.5D * sine;
        double zBottomRight = 0.5D + 0.5D * cosine + 0.3D * sine;
        double xBottomLeft = 0.5D + 0.3D * cosine + 0.5D * sine;
        double zBottomLeft = 0.5D - 0.5D * cosine + 0.3D * sine;
        IIcon front = plant.sunflowerIcons[0];
        vertex(output, x + xTopLeft, y + 1.0D, z + zTopLeft,
            front.getMinU(), front.getMaxV(), red, green, blue);
        vertex(output, x + xTopRight, y + 1.0D, z + zTopRight,
            front.getMaxU(), front.getMaxV(), red, green, blue);
        vertex(output, x + xBottomRight, y, z + zBottomRight,
            front.getMaxU(), front.getMinV(), red, green, blue);
        vertex(output, x + xBottomLeft, y, z + zBottomLeft,
            front.getMinU(), front.getMinV(), red, green, blue);
        IIcon back = plant.sunflowerIcons[1];
        vertex(output, x + xTopRight, y + 1.0D, z + zTopRight,
            back.getMinU(), back.getMaxV(), red, green, blue);
        vertex(output, x + xTopLeft, y + 1.0D, z + zTopLeft,
            back.getMaxU(), back.getMaxV(), red, green, blue);
        vertex(output, x + xBottomLeft, y, z + zBottomLeft,
            back.getMaxU(), back.getMinV(), red, green, blue);
        vertex(output, x + xBottomRight, y, z + zBottomRight,
            back.getMinU(), back.getMinV(), red, green, blue);
        return true;
    }

    private static void vertex(AppearanceMesh.Builder out, double x, double y, double z, float u, float v,
        float red, float green, float blue) {
        out.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }
}
