package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.Arrays;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.platform.forge.content.MalisisDoorsStateCodec;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** 空间字段按 MalisisDoors read/writeToNBT 声明的结构解释；其余同名 x/y/z 作为来源保留。
 * descriptor 的数字 block 表示门方块身份，BigDoor 的字符串 block 表示框架材质，各按所属结构解释。
 */
final class MalisisDoorsNbtRestore {
    private static final int[][] SIDES={{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    private static final String[] MIN={"minX","minY","minZ"},MAX={"maxX","maxY","maxZ"};
    private MalisisDoorsNbtRestore(){}
    static NBTTagCompound transform(String identity,int metadata,NBTTagCompound source,SpatialTransform orientation,Context context)throws IOException{
        if(source==null)return null;
        NBTTagCompound tag=(NBTTagCompound)source.copy();
        return apply(identity,metadata,tag,orientation,context,false)?tag:null;
    }
    private static boolean apply(String identity,int metadata,NBTTagCompound tag,SpatialTransform orientation,Context context,boolean nested)throws IOException{
        if(nested)context.relocate(tag,"x","y","z");
        Definition definition=MalisisDoorsContracts.source(identity);
        if(definition==null){
            if(orientation.isTranslation())return true;
            // 原版空间适配解释已知 TE 方向，未知扩展字段原样保留。
            ForgeCreativeRestoreContent.Cell cell=ForgeSpatialNbtRestore.transform(new ForgeCreativeRestoreContent.Cell(identity,metadata,tag),metadata,orientation);
            if(cell==null)return false;
            if(cell.tag!=tag){for(Object key:cell.tag.func_150296_c())tag.setTag((String)key,cell.tag.getTag((String)key));}
            return true;
        }
        Family family=definition.family;
        if(family==Family.COLLISION||family==Family.BIG_DOOR){
            require(tag,"mainBlockSet",1);
            if(tag.getBoolean("mainBlockSet")&&!mainLink(tag,orientation,context))return false;
        }
        if((family==Family.HATCH||family==Family.FORCEFIELD||family==Family.BIG_DOOR)&&tag.hasKey("multiBlock")){
            require(tag,"multiBlock",10);if(!multiBlock(tag.getCompoundTag("multiBlock"),orientation,context))return false;
        }
        if(orientation.isTranslation()){
            // 平移也必须走复制实体的明确结构，更新其根坐标及内部链接。
            return family!=Family.VANISHING||copied(tag,orientation,context);
        }
        switch(family){
            case CUSTOM_DOOR:
                if(!material(tag,"frame","frameMetadata",orientation)||!material(tag,"topMaterial","topMaterialMetadata",orientation)
                    ||!material(tag,"bottomMaterial","bottomMaterialMetadata",orientation))return false;
                break;
            case BIG_DOOR:
                if(tag.hasKey("block",8)){
                    int next=MalisisDoorsStateCodec.transformMetadata(tag.getString("block"),integer(tag,"metadata"),orientation);
                    if(next<0)return false;tag.setInteger("metadata",next);
                }
                break;
            case MIXED:
                if(!material(tag,"block1","metadata1",orientation)||!material(tag,"block2","metadata2",orientation))return false;
                break;
            case VANISHING:
                if(!copied(tag,orientation,context))return false;
                if(tag.hasKey("Directions")){
                    require(tag,"Directions",9);NBTTagList directions=tag.getTagList("Directions",10);
                    for(int i=0;i<directions.tagCount();i++){
                        NBTTagCompound direction=directions.getCompoundTagAt(i);int next=direction(integer(direction,"direction"),orientation);
                        if(next<0)return false;direction.setInteger("direction",next);
                    }
                }
                break;
            default: break;
        }
        return true;
    }
    private static boolean mainLink(NBTTagCompound tag,SpatialTransform orientation,Context context)throws IOException{
        long[] local=context.local(integer(tag,"mainBlockX"),integer(tag,"mainBlockY"),integer(tag,"mainBlockZ"));
        context.relocate(tag,"mainBlockX","mainBlockY","mainBlockZ");
        if(orientation.isTranslation())return true;
        MalisisDoorsRestore.Source main=context.restore.neighbor(context.reader,local[0],local[1],local[2],context.limit);
        if(main==null)return false;
        // mainBlockMeta 保存主方块 metadata，按主方块身份解释；collision helper 使用自身形状与方向编码。
        int next=MalisisDoorsStateCodec.transformMetadata(main.identity,integer(tag,"mainBlockMeta"),orientation);
        if(next<0)return false;tag.setInteger("mainBlockMeta",next);return true;
    }
    private static boolean multiBlock(NBTTagCompound tag,SpatialTransform orientation,Context context)throws IOException{
        context.relocate(tag,"x","y","z");
        if(orientation.isTranslation())return true;
        int before=tag.hasKey("direction")?integer(tag,"direction"):6,after=before==6?6:direction(before,orientation);
        if(after<0)return false;
        boolean bounds=false;for(String key:MIN)bounds|=tag.hasKey(key);for(String key:MAX)bounds|=tag.hasKey(key);
        if(bounds){
            double[] min=new double[3],max=new double[3];Arrays.fill(min,Double.POSITIVE_INFINITY);Arrays.fill(max,Double.NEGATIVE_INFINITY);
            double[] low=new double[3],high=new double[3];
            for(int axis=0;axis<3;axis++){
                require(tag,MIN[axis],6);require(tag,MAX[axis],6);low[axis]=tag.getDouble(MIN[axis]);high[axis]=tag.getDouble(MAX[axis]);
                if(!Double.isFinite(low[axis])||!Double.isFinite(high[axis])||low[axis]>high[axis])throw new IOException("MalisisDoors多格边界非法");
            }
            // MultiBlock.getBounds 先按 direction 展开规范局部边界；变换后再逆回新的局部基底。
            for(int corner=0;corner<8;corner++){
                double[] point=oriented(new double[]{(corner&1)==0?low[0]:high[0],(corner&2)==0?low[1]:high[1],(corner&4)==0?low[2]:high[2]},before,false);
                point=orientation.direction(point[0]-.5D,point[1]-.5D,point[2]-.5D);
                for(int axis=0;axis<3;axis++)point[axis]+=.5D;
                point=oriented(point,after,true);
                for(int axis=0;axis<3;axis++){min[axis]=Math.min(min[axis],point[axis]);max[axis]=Math.max(max[axis],point[axis]);}
            }
            for(int axis=0;axis<3;axis++){tag.setDouble(MIN[axis],min[axis]);tag.setDouble(MAX[axis],max[axis]);}
        }
        if(tag.hasKey("direction"))tag.setInteger("direction",after);return true;
    }
    /** 与 MultiBlock.getBounds 的换轴/偏移同一约定；WEST 的反射与换轴可交换。 */
    private static double[] oriented(double[] point,int side,boolean inverse){
        if(!inverse&&(side==4||side==5))swap(point);
        if(side==3||side==4)point[0]=1-point[0];
        if(side==2||side==4)point[2]=1-point[2];
        if(inverse&&(side==4||side==5))swap(point);
        return point;
    }
    private static void swap(double[] point){double x=point[0];point[0]=point[2];point[2]=x;}
    private static boolean copied(NBTTagCompound tag,SpatialTransform orientation,Context context)throws IOException{
        if(!tag.hasKey("BlockID")||integer(tag,"BlockID")==0)return true;
        String identity=block(integer(tag,"BlockID"));int metadata=integer(tag,"BlockMetadata");
        int next=MalisisDoorsStateCodec.transformMetadata(identity,metadata,orientation);if(next<0)return false;
        if(tag.hasKey("copiedTileEntity")){
            require(tag,"copiedTileEntity",10);
            if(!apply(identity,metadata,tag.getCompoundTag("copiedTileEntity"),orientation,context,true))return false;
        }
        tag.setInteger("BlockMetadata",next);return true;
    }
    static boolean customMaterials(NBTTagCompound source,SpatialTransform orientation)throws IOException{
        if(source==null||orientation.isTranslation())return true;
        NBTTagCompound tag=(NBTTagCompound)source.copy();
        return material(tag,"frame","frameMetadata",orientation)&&material(tag,"topMaterial","topMaterialMetadata",orientation)
            &&material(tag,"bottomMaterial","bottomMaterialMetadata",orientation);
    }
    private static boolean material(NBTTagCompound tag,String blockKey,String metadataKey,SpatialTransform orientation)throws IOException{
        if(!tag.hasKey(blockKey))return true;
        String identity=block(integer(tag,blockKey));int metadata=integer(tag,metadataKey);
        int next=MalisisDoorsStateCodec.transformMetadata(identity,metadata,orientation);if(next<0)return false;
        tag.setInteger(metadataKey,next);return true;
    }
    private static String block(int id)throws IOException{
        Block block=Block.getBlockById(id);String identity=block==null?null:(String)Block.blockRegistry.getNameForObject(block);
        if(identity==null||Block.getIdFromBlock(block)!=id)throw new IOException("MalisisDoors来源引用未注册方块："+id);
        return identity;
    }
    private static int direction(int side,SpatialTransform transform){
        if(side<0||side>=SIDES.length)return -1;
        double[] vector=transform.direction(SIDES[side][0],SIDES[side][1],SIDES[side][2]);
        for(int candidate=0;candidate<SIDES.length;candidate++)if(vector[0]==SIDES[candidate][0]&&vector[1]==SIDES[candidate][1]&&vector[2]==SIDES[candidate][2])return candidate;
        return -1;
    }
    private static int integer(NBTTagCompound tag,String key)throws IOException{require(tag,key,3);return tag.getInteger(key);}
    private static void require(NBTTagCompound tag,String key,int type)throws IOException{if(!tag.hasKey(key,type))throw new IOException("MalisisDoors来源字段缺失或类型不符："+key);}
    static final class Context{
        final MalisisDoorsRestore restore;final BodyReader reader;final long x,y,z,limit;final NBTTagCompound origin;final SpatialTransform position;
        Context(MalisisDoorsRestore restore,BodyReader reader,long x,long y,long z,NBTTagCompound origin,SpatialTransform position,long limit){
            this.restore=restore;this.reader=reader;this.x=x;this.y=y;this.z=z;this.origin=origin;this.position=position;this.limit=limit;
        }
        long[] local(int worldX,int worldY,int worldZ)throws IOException{
            // 来源根 xyz 表示捕获时的世界格位，x/y/z 参数表示正文局部格位；绝对链接先按根坐标差换算为 local。
            return new long[]{Math.addExact(x,Math.subtractExact((long)worldX,integer(origin,"x"))),
                Math.addExact(y,Math.subtractExact((long)worldY,integer(origin,"y"))),Math.addExact(z,Math.subtractExact((long)worldZ,integer(origin,"z")))};
        }
        void relocate(NBTTagCompound tag,String xKey,String yKey,String zKey)throws IOException{
            long[] local=local(integer(tag,xKey),integer(tag,yKey),integer(tag,zKey));
            long[] target=position.cell(local[0],local[1],local[2]);
            try{tag.setInteger(xKey,Math.toIntExact(target[0]));tag.setInteger(yKey,Math.toIntExact(target[1]));tag.setInteger(zKey,Math.toIntExact(target[2]));}
            catch(ArithmeticException failure){throw new IOException("MalisisDoors实体链接超出宿主坐标范围",failure);}
        }
    }
}
