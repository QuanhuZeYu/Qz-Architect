package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;

/**
 * 材料指纹的可逆性与单射性（{@link MaterialIdentities#fingerprintOf} 与包内 {@code parseFingerprint}）。
 *
 * <p><b>为什么必须有</b>：指纹同时是「容器身份判据」与「掉落返还的还原依据」。独立审查实测早先的
 * {@code NBTTagCompound#toString()} 形态有三类失效：① 两份不同的字节数组得到<b>同一个指纹</b>
 * （身份碰撞 ⇒ 两条需求并成一条账）；② 含引号的字符串反解抛异常（静默降级成无 NBT 物品）；
 * ③ {@code [3 bytes]} 被反解成 {@code [0:"3 bytes"]}——不抛异常，但拿到的是错误 NBT。</p>
 */
public class MaterialFingerprintTest {

    /** 不同的字节数组内容必须得到不同指纹——这正是审查实测的碰撞场景。 */
    @Test
    public void byteArraysDoNotCollide() {
        NBTTagCompound first = new NBTTagCompound();
        first.setTag("blob", new NBTTagByteArray(new byte[] { 1, 2, 3 }));
        NBTTagCompound second = new NBTTagCompound();
        second.setTag("blob", new NBTTagByteArray(new byte[] { 9, 9, 9 }));

        assertFalse("两份不同内容不得得到同一个指纹",
            MaterialIdentities.fingerprintOf(first).equals(MaterialIdentities.fingerprintOf(second)));
    }

    /** 含引号的字符串必须无损往返（早先的文本形态会在反解时抛异常）。 */
    @Test
    public void quotedStringsRoundTrip() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setTag("Text1", new NBTTagString("say \"hi\""));

        assertEquals(nbt, MaterialIdentities.parseFingerprint(MaterialIdentities.fingerprintOf(nbt)));
    }

    /** 各类型往返恒等（数值、字符串、嵌套复合、列表、字节数组）。 */
    @Test
    public void everyValueTypeRoundTrips() {
        NBTTagCompound nested = new NBTTagCompound();
        nested.setInteger("v", 1);
        NBTTagList list = new NBTTagList();
        list.appendTag(new NBTTagString("a"));
        list.appendTag(new NBTTagByte((byte) 7));
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setInteger("int", 42);
        nbt.setByte("byte", (byte) -3);
        nbt.setString("string", "带中文与 \" 引号");
        nbt.setTag("nested", nested);
        nbt.setTag("list", list);
        nbt.setTag("bytes", new NBTTagByteArray(new byte[] { 0, 127, -128 }));

        assertEquals(nbt, MaterialIdentities.parseFingerprint(MaterialIdentities.fingerprintOf(nbt)));
    }

    /** 同一内容的两次指纹必须一致（否则容器里同一种材料会被记成两条）。 */
    @Test
    public void fingerprintsAreDeterministic() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");

        assertEquals(MaterialIdentities.fingerprintOf(nbt), MaterialIdentities.fingerprintOf(nbt));
    }

    /** 已废弃的文本形态不再被当作有效指纹：解析不出来就按「无法还原」处理，绝不静默给出错误 NBT。 */
    @Test
    public void legacyTextFingerprintsAreNotDecoded() {
        assertNull(MaterialIdentities.parseFingerprint("{v:1,}"));
        assertNull(MaterialIdentities.parseFingerprint("{blob:[3 bytes],}"));
        assertNull(MaterialIdentities.parseFingerprint(""));
    }
}
