package club.heiqi.qz_architect.platform.forge.content;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.item.Item;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import cpw.mods.fml.common.Loader;

/** 宿主线程冻结实际放置物品；独立 DoorItem 使用带 item. 前缀的物品注册名。 */
public final class MalisisDoorsMaterialItems {

    private MalisisDoorsMaterialItems() {}

    public static Map<String, MaterialDemand.Row> snapshot() {
        Map<String, MaterialDemand.Row> items = new HashMap<>();
        if (!Loader.isModLoaded("malisisdoors")) return Collections.unmodifiableMap(items);
        for (Definition definition : MalisisDoorsContracts.definitions()) {
            Block block = (Block) Block.blockRegistry.getObject(definition.identity);
            if (block == null || !definition.identity.equals(Block.blockRegistry.getNameForObject(block))
                || !block.getClass()
                    .getName()
                    .startsWith("net.malisis.doors."))
                continue;
            String itemIdentity;
            switch (definition.family) {
                case DOOR:
                    itemIdentity = definition.identity.startsWith("minecraft:") ? definition.identity
                        : "malisisdoors:item." + definition.identity.substring("malisisdoors:".length());
                    break;
                case TRAPDOOR:
                case FENCE_GATE:
                case SENSOR:
                case MIXER:
                case FACTORY:
                case GARAGE:
                case LADDER:
                    itemIdentity = definition.identity;
                    break;
                default:
                    // 配置物品与多方块主从关系由专用内容能力提供。
                    continue;
            }
            Object item = Item.itemRegistry.getObject(itemIdentity);
            if (item instanceof Item && itemIdentity.equals(Item.itemRegistry.getNameForObject(item)))
                items.put(definition.contract, new MaterialDemand.Row(itemIdentity, 0, 1));
        }
        return Collections.unmodifiableMap(items);
    }
}
