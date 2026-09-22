package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/**
 * {@link RequiredItemStack} 的匹配与身份键语义。
 *
 * <p>被测逻辑只使用 Item 身份、损害值与 NBT，不读原版注册表；纯 JUnit JVM 无法初始化原版
 * 注册表（FML {@code GameData} 的注册路径要求 LaunchClassLoader），因此这里用两个自建 Item
 * 实例承担“同物品 / 异物品”区分，而不是 {@code Blocks.stone} 之类的已注册方块物品。
 */
public class RequiredItemStackTest {

    private static final Item ITEM = new Item().setUnlocalizedName("test:requirement");
    private static final Item OTHER_ITEM = new Item().setUnlocalizedName("test:other");

    @Test
    public void matchesRequiresSameItemAndDamageAndIgnoresNbtWhenAbsent() {
        RequiredItemStack plain = RequiredItemStack.of(ITEM, 0, null);

        assertTrue(plain.matches(new ItemStack(ITEM, 1, 0)));
        assertFalse(plain.matches(new ItemStack(ITEM, 1, 1)));
        assertFalse(plain.matches(new ItemStack(OTHER_ITEM, 1, 0)));
        assertFalse(plain.matches(null));
        ItemStack withNbt = new ItemStack(ITEM, 1, 0);
        withNbt.setTagInfo("SomeTag", new NBTTagCompound());
        assertTrue("requirement without NBT must ignore stack NBT", plain.matches(withNbt));
    }

    @Test
    public void matchesWithNbtComparesTheBlockEntityTagCompound() {
        NBTTagCompound required = new NBTTagCompound();
        required.setString("id", "Chest");
        RequiredItemStack chest = RequiredItemStack.of(ITEM, 0, required);

        ItemStack plainStack = new ItemStack(ITEM, 1, 0);
        assertFalse(chest.matches(plainStack));

        ItemStack matching = new ItemStack(ITEM, 1, 0);
        matching.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, required.copy());
        assertTrue(chest.matches(matching));

        ItemStack different = new ItemStack(ITEM, 1, 0);
        NBTTagCompound other = new NBTTagCompound();
        other.setString("id", "Furnace");
        different.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, other);
        assertFalse(chest.matches(different));
    }

    @Test
    public void identityKeyAggregatesEquivalentRequirements() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        RequiredItemStack first = RequiredItemStack.of(ITEM, 0, nbt);
        RequiredItemStack same = RequiredItemStack.of(ITEM, 0, (NBTTagCompound) nbt.copy());
        RequiredItemStack otherDamage = RequiredItemStack.of(ITEM, 1, nbt);
        RequiredItemStack noNbt = RequiredItemStack.of(ITEM, 0, null);

        assertEquals(first.requirement(), same.requirement());
        assertEquals(first.requirement().hashCode(), same.requirement().hashCode());
        assertNotEquals(first.requirement(), otherDamage.requirement());
        assertNotEquals(first.requirement(), noNbt.requirement());

        Map<Object, Integer> counts = new HashMap<Object, Integer>();
        for (RequiredItemStack entry : new RequiredItemStack[] { first, same, noNbt }) {
            Object key = entry.requirement();
            counts.put(key, Integer.valueOf(counts.getOrDefault(key, Integer.valueOf(0)).intValue() + 1));
        }
        assertEquals(2, counts.size());
        assertEquals(Integer.valueOf(2), counts.get(first.requirement()));
        assertEquals(Integer.valueOf(1), counts.get(noNbt.requirement()));
    }

    @Test
    public void tileEntityNbtIsDefensivelyCopied() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        RequiredItemStack required = RequiredItemStack.of(ITEM, 0, nbt);
        nbt.setString("id", "Tampered");

        assertEquals("Chest", required.getTileEntityNbt().getString("id"));
        required.getTileEntityNbt().setString("id", "Tampered");
        assertEquals("Chest", required.getTileEntityNbt().getString("id"));
    }
}
