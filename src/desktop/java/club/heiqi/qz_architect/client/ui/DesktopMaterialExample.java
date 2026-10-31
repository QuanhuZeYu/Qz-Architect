package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;

/** 桌面备料样例提供分页、精确变体和部分转移事实，页面使用正式业务入口。 */
final class DesktopMaterialExample {

    private final UUID instance;
    private final MaterialContainer inventory = new MaterialContainer();
    private final Materials.Source[] backpack = new Materials.Source[Materials.MAX_SOURCES];
    private final List<MaterialDemand.Row> requirements = new ArrayList<>();

    DesktopMaterialExample(UUID instance) {
        this.instance = instance;
        String[] identities = { "stone", "cobblestone", "dirt", "sand", "gravel", "glass", "chest", "bed", "oak_stairs",
            "planks", "log", "torch", "brick", "stonebrick", "furnace", "ladder", "rail", "redstone", "iron_ingot",
            "gold_ingot" };
        for (int i = 0; i < 96; i++) {
            MaterialDemand.Row row = new MaterialDemand.Row(
                "minecraft:" + identities[i % identities.length],
                i / identities.length,
                128 + (i % 5) * 32);
            requirements.add(row);
            if (i < identities.length) inventory.add(
                new MaterialContainer.Key(row.key(), row.identity, row.damage, null),
                i % 5 == 0 ? row.count : 32 + i);
        }
        for (int slot = 0; slot < backpack.length; slot++) {
            MaterialDemand.Row base = requirements.get(slot % identities.length);
            MaterialDemand.Row item = new MaterialDemand.Row(
                base.identity,
                base.damage,
                1,
                slot == 12 ? new byte[] { 1 } : null);
            backpack[slot] = new Materials.Source(
                slot,
                item.key(),
                item.identity,
                item.damage,
                item.data(),
                item.identity,
                slot % 3 == 0 ? 16 : 64);
        }
    }

    MaterialDemand.Page demand(String query, String cursor) {
        List<MaterialDemand.Row> rows = new ArrayList<>();
        int offset = offset(cursor), visited = 0;
        String next = null;
        for (MaterialDemand.Row row : requirements) {
            if (!row.identity.contains(query.toLowerCase(Locale.ROOT))) continue;
            if (visited++ < offset) continue;
            if (rows.size() == MaterialDemand.MAX_ROWS) {
                next = Integer.toString(offset + rows.size());
                break;
            }
            rows.add(row);
        }
        return new MaterialDemand.Page(rows, next != null, next, 0);
    }

    MaterialPreparation.Page preparation(String query, MaterialPreparation.Filter filter, String cursor,
        boolean locked) {
        List<MaterialPreparation.Item> rows = new ArrayList<>();
        int offset = offset(cursor), visited = 0;
        String next = null;
        for (MaterialDemand.Row row : requirements) {
            if (!row.identity.contains(query.toLowerCase(Locale.ROOT))) continue;
            MaterialContainer.Entry entry = inventory.entry(row.key());
            long available = 0;
            for (Materials.Source source : backpack)
                if (source != null && source.key.equals(row.key())) available += source.available;
            MaterialPreparation.Item item = new MaterialPreparation.Item(
                row,
                row.key(),
                entry == null ? 0 : entry.count,
                available);
            if (!filter.accepts(item)) continue;
            if (visited++ < offset) continue;
            if (rows.size() == MaterialDemand.MAX_ROWS) {
                next = Integer.toString(offset + rows.size());
                break;
            }
            rows.add(item);
        }
        return new MaterialPreparation.Page(rows, inventory.revision(), 0, locked, next);
    }

    Materials.Page page(String cursor, long factsRevision, boolean locked) {
        int offset = offset(cursor), visited = 0;
        boolean more = false;
        List<Materials.Row> rows = new ArrayList<>();
        for (MaterialContainer.Entry entry : inventory.entries()) {
            if (visited++ < offset) continue;
            if (rows.size() == Materials.MAX_ROWS) {
                more = true;
                break;
            }
            rows.add(
                new Materials.Row(
                    entry.item.key,
                    entry.item.identity,
                    entry.item.damage,
                    entry.item.tag(),
                    0,
                    entry.count));
        }
        List<Materials.Source> sources = new ArrayList<>();
        for (Materials.Source source : backpack) if (source != null) sources.add(source);
        return new Materials.Page(
            instance,
            inventory.revision(),
            factsRevision,
            more,
            !inventory.empty(),
            locked,
            more ? Integer.toString(offset + rows.size()) : "",
            rows,
            sources);
    }

    Materials.Result fill(int slot, String key, long revision) {
        current(revision);
        Materials.Source source = backpack[slot];
        if (source == null || !source.key.equals(key)) throw new IllegalArgumentException("背包物品已变化，请刷新");
        inventory.add(
            new MaterialContainer.Key(source.key, source.identity, source.damage, source.data()),
            source.available);
        backpack[slot] = null;
        return result(source.available, source.available);
    }

    Materials.Result replenish(String selected, long amount, long revision) {
        current(revision);
        if (amount <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        long requested = 0, moved = 0;
        for (MaterialDemand.Row row : requirements) {
            if (selected != null && !selected.equals(row.key())) continue;
            MaterialContainer.Entry stored = inventory.entry(row.key());
            long need = Math.min(amount, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
            requested += need;
            for (int slot = 0; slot < backpack.length && need > 0; slot++) {
                Materials.Source source = backpack[slot];
                if (source == null || !source.key.equals(row.key())) continue;
                int transferred = (int) Math.min(need, source.available);
                inventory.add(
                    new MaterialContainer.Key(source.key, source.identity, source.damage, source.data()),
                    transferred);
                backpack[slot] = transferred == source.available ? null
                    : new Materials.Source(
                        slot,
                        source.key,
                        source.identity,
                        source.damage,
                        source.data(),
                        source.name,
                        source.available - transferred);
                need -= transferred;
                moved += transferred;
            }
        }
        return result(moved, requested);
    }

    Materials.Result create(String selected, long amount, long revision) {
        current(revision);
        if (amount <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        long moved = 0;
        boolean found = selected == null;
        for (MaterialDemand.Row row : requirements) {
            if (selected != null && !selected.equals(row.key())) continue;
            found = true;
            MaterialContainer.Entry stored = inventory.entry(row.key());
            long need = Math.min(amount, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
            long next = Math.addExact(moved, need);
            if (need > 0)
                inventory.add(new MaterialContainer.Key(row.key(), row.identity, row.damage, row.data()), need);
            moved = next;
        }
        if (!found) throw new IllegalArgumentException("该材料已不在蓝图需求中，请刷新");
        return result(moved, moved);
    }

    Materials.Result withdraw(String key, long amount, long revision) {
        current(revision);
        if (amount <= 0) throw new IllegalArgumentException("取回数量须为正整数");
        MaterialContainer.Entry entry = inventory.entry(key);
        if (entry == null) throw new IllegalArgumentException("库存物品已变化，请刷新");
        long requested = Math.min(amount, entry.count), remaining = requested;
        for (int phase = 0; phase < 2 && remaining > 0; phase++)
            for (int slot = 0; slot < backpack.length && remaining > 0; slot++) {
                Materials.Source source = backpack[slot];
                if ((phase == 0) != (source != null) || source != null && !source.key.equals(key)) continue;
                int transferred = (int) Math.min(remaining, 64 - (source == null ? 0 : source.available));
                if (transferred <= 0) continue;
                backpack[slot] = new Materials.Source(
                    slot,
                    key,
                    entry.item.identity,
                    entry.item.damage,
                    entry.item.tag(),
                    entry.item.identity,
                    (source == null ? 0 : source.available) + transferred);
                remaining -= transferred;
            }
        long moved = requested - remaining;
        if (moved > 0) inventory.remove(key, moved);
        return result(moved, requested);
    }

    private void current(long revision) {
        if (revision != inventory.revision()) throw new IllegalArgumentException("实例库存已变化，请刷新");
    }

    private static int offset(String cursor) {
        return cursor == null || cursor.isEmpty() ? 0 : Integer.parseInt(cursor);
    }

    private Materials.Result result(long moved, long requested) {
        return new Materials.Result(
            instance,
            moved == requested ? Materials.Code.OK : Materials.Code.PARTIAL,
            moved,
            requested,
            inventory.revision(),
            0,
            false,
            "");
    }
}
