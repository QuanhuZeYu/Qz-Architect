package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

public class RequiredItemStackTest {

    private static final Item STONE = Item.getItemFromBlock(Blocks.stone);

    @Test
    public void matchesRequiresSameItemAndDamageAndIgnoresNbtWhenAbsent() {
        RequiredItemStack plain = RequiredItemStack.of(STONE, 0, null);

        assertTrue(plain.matches(new ItemStack(STONE, 1, 0)));
        assertFalse(plain.matches(new ItemStack(STONE, 1, 1)));
        assertFalse(plain.matches(new ItemStack(Item.getItemFromBlock(Blocks.dirt), 1, 0)));
        assertFalse(plain.matches(null));
        ItemStack withNbt = new ItemStack(STONE, 1, 0);
        withNbt.setTagInfo("SomeTag", new NBTTagCompound());
        assertTrue("requirement without NBT must ignore stack NBT", plain.matches(withNbt));
    }

    @Test
    public void matchesWithNbtComparesTheBlockEntityTagCompound() {
        NBTTagCompound required = new NBTTagCompound();
        required.setString("id", "Chest");
        RequiredItemStack chest = RequiredItemStack.of(STONE, 0, required);

        ItemStack plainStack = new ItemStack(STONE, 1, 0);
        assertFalse(chest.matches(plainStack));

        ItemStack matching = new ItemStack(STONE, 1, 0);
        matching.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, required.copy());
        assertTrue(chest.matches(matching));

        ItemStack different = new ItemStack(STONE, 1, 0);
        NBTTagCompound other = new NBTTagCompound();
        other.setString("id", "Furnace");
        different.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, other);
        assertFalse(chest.matches(different));
    }

    @Test
    public void identityKeyAggregatesEquivalentRequirements() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        RequiredItemStack first = RequiredItemStack.of(STONE, 0, nbt);
        RequiredItemStack same = RequiredItemStack.of(STONE, 0, (NBTTagCompound) nbt.copy());
        RequiredItemStack otherDamage = RequiredItemStack.of(STONE, 1, nbt);
        RequiredItemStack noNbt = RequiredItemStack.of(STONE, 0, null);

        assertEquals(first.identityKey(), same.identityKey());
        assertEquals(first.identityKey().hashCode(), same.identityKey().hashCode());
        assertNotEquals(first.identityKey(), otherDamage.identityKey());
        assertNotEquals(first.identityKey(), noNbt.identityKey());

        Map<Object, Integer> counts = new HashMap<Object, Integer>();
        for (RequiredItemStack entry : new RequiredItemStack[] { first, same, noNbt }) {
            Object key = entry.identityKey();
            counts.put(key, Integer.valueOf(counts.getOrDefault(key, Integer.valueOf(0)).intValue() + 1));
        }
        assertEquals(2, counts.size());
        assertEquals(Integer.valueOf(2), counts.get(first.identityKey()));
        assertEquals(Integer.valueOf(1), counts.get(noNbt.identityKey()));
    }

    @Test
    public void tileEntityNbtIsDefensivelyCopied() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        RequiredItemStack required = RequiredItemStack.of(STONE, 0, nbt);
        nbt.setString("id", "Tampered");

        assertEquals("Chest", required.getTileEntityNbt().getString("id"));
        required.getTileEntityNbt().setString("id", "Tampered");
        assertEquals("Chest", required.getTileEntityNbt().getString("id"));
    }
}
