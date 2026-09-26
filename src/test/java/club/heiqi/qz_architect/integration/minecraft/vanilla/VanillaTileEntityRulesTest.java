package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;

/** 防止组件空间字段重复变换、实体身份串用与持久数据被材料语义误删。 */
public class VanillaTileEntityRulesTest {
    private final MinecraftTileEntityDataAdapter trusted = new MinecraftTileEntityDataAdapter(16, 4096);
    @Test public void skullYawTransformsOnceWhileWallYawAndOwnerRemainStored() throws Exception {
        NBTTagCompound nbt = tag("Skull");
        nbt.setByte("SkullType", (byte)3); nbt.setByte("Rot", (byte)1);
        NBTTagCompound owner = new NBTTagCompound(); owner.setString("Name", "Builder"); nbt.setTag("Owner", owner);
        BlueprintContent floor = content("skull", 1, nbt);
        ComponentData data = transformed("Skull", floor, 1, OrthogonalTransform.quarterTurnY()).value()[0];
        NBTTagCompound result = decode(data);
        assertEquals(5, result.getByte("Rot")); assertEquals(owner, result.getCompoundTag("Owner"));
        assertEquals(1, decode(floor.getComponents()[0]).getByte("Rot"));
        ComponentData wall = transformed("Skull", content("skull", 2, nbt), 5, OrthogonalTransform.quarterTurnY()).value()[0];
        assertEquals(1, decode(wall).getByte("Rot"));
        ComponentData mirrored = transformed("Skull", floor, 1, OrthogonalTransform.mirrorX()).value()[0];
        assertEquals(15, decode(mirrored).getByte("Rot"));
    }
    @Test public void storedScalarFieldsSurviveWithoutInventingAnimationState() throws Exception {
        NBTTagCompound sign = tag("Sign");
        for (int i = 1; i <= 4; i++) sign.setString("Text" + i, "文字" + i);
        assertEquals(sign, decode(transformed("Sign", content("standing_sign", 0, sign), 4, OrthogonalTransform.quarterTurnY()).value()[0]));
        NBTTagCompound furnace = tag("Furnace");
        furnace.setShort("BurnTime", (short)97); furnace.setShort("CookTime", (short)120);
        furnace.setString("CustomName", "锻炉");
        assertEquals(furnace, decode(transformed("Furnace", content("lit_furnace", 2, furnace), 5, OrthogonalTransform.quarterTurnY()).value()[0]));
        NBTTagCompound pot = tag("FlowerPot"); pot.setInteger("Item", 6); pot.setInteger("Data", 2);
        assertEquals(pot, decode(transformed("FlowerPot", content("flower_pot", 0, pot), 0, OrthogonalTransform.identity()).value()[0]));
        NBTTagCompound record = tag("RecordPlayer"); NBTTagCompound item = new NBTTagCompound();
        item.setShort("id", (short)2256); item.setByte("Count", (byte)1); item.setShort("Damage", (short)0); record.setTag("RecordItem", item);
        assertEquals(record, decode(transformed("RecordPlayer", content("jukebox", 1, record), 1, OrthogonalTransform.identity()).value()[0]));
        assertNull(VanillaTileEntityRules.forEntityId("Invented", trusted));
    }
    @Test public void identityAlsoRejectsWrongEntityAndUnrecoverablePiston() throws Exception {
        assertEquals(ConversionResult.Kind.UNSUPPORTED,
            transformed("Sign", content("standing_sign", 0, tag("Chest")), 0, OrthogonalTransform.identity()).kind());
        assertEquals(ConversionResult.Kind.UNSUPPORTED,
            transformed("Chest", content("furnace", 2, tag("Chest")), 2, OrthogonalTransform.identity()).kind());
        NBTTagCompound piston = tag("Piston"); piston.setInteger("blockId", 1); piston.setInteger("blockData", 0);
        piston.setInteger("facing", 5); piston.setFloat("progress", 0.5F); piston.setBoolean("extending", true);
        assertEquals(ConversionResult.Kind.UNSUPPORTED,
            transformed("Piston", content("piston_extension", 5, piston), 5, OrthogonalTransform.identity()).kind());
    }
    @Test public void componentTransformCannotBypassTrailingBytesDepthOrIdentity() throws Exception {
        ComponentData valid = content("standing_sign", 0, tag("Sign")).getComponents()[0];
        byte[] trailing = Arrays.copyOf(valid.getPayload(), valid.getPayload().length + 1);
        BlueprintContent malformed = new BlueprintContent(VanillaBlockStateEncoding.encode(ContentId.parse("minecraft:standing_sign"), 0),
            new ComponentData[] { new ComponentData(valid.getId(), valid.getSchema(), null, trailing) });
        assertThrows(IOException.class, () -> transformed("Sign", malformed, 0, OrthogonalTransform.identity()));
        NBTTagCompound deep = tag("Sign"), child = deep;
        for (int i = 0; i < 20; i++) { NBTTagCompound next = new NBTTagCompound(); child.setTag("nested", next); child = next; }
        BlueprintContent excessive = content("standing_sign", 0, deep);
        assertThrows(IOException.class, () -> transformed("Sign", excessive, 0, OrthogonalTransform.identity()));
        assertThrows(IOException.class, () -> transformed("Sign", content("standing_sign", 0, new NBTTagCompound()), 0, OrthogonalTransform.identity()));
    }
    private ConversionResult<ComponentData[]> transformed(String entity, BlueprintContent content, int meta, OrthogonalTransform transform) throws IOException {
        return VanillaTileEntityRules.forEntityId(entity, trusted).transform(content,
            VanillaBlockStateEncoding.encode(content.getState().getType(), meta), transform);
    }
    static NBTTagCompound tag(String id) { NBTTagCompound nbt = new NBTTagCompound(); nbt.setString("id", id); return nbt; }
    static BlueprintContent content(String id, int meta, NBTTagCompound nbt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); CompressedStreamTools.write(nbt, new DataOutputStream(bytes));
        return new BlueprintContent(VanillaBlockStateEncoding.encode(ContentId.parse("minecraft:" + id), meta),
            new ComponentData[] { new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, bytes.toByteArray()) });
    }
    static NBTTagCompound decode(ComponentData data) throws IOException {
        return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(data.getPayload())));
    }
}
