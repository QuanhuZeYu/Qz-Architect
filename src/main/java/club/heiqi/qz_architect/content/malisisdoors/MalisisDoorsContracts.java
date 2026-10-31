package club.heiqi.qz_architect.content.malisisdoors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MalisisDoors 的内容身份与语义族；来源注册名独立保留，原版替换按实际实现映射契约。 */
public final class MalisisDoorsContracts {

    public enum Family {
        DOOR,
        TRAPDOOR,
        FENCE_GATE,
        SENSOR,
        VANISHING,
        MIXED,
        MIXER,
        GARAGE,
        FACTORY,
        CUSTOM_DOOR,
        HATCH,
        LADDER,
        BIG_DOOR,
        FORCEFIELD,
        COLLISION
    }

    public static final class Definition {

        public final String identity, contract;
        public final Family family;

        private Definition(String identity, String contract, Family family) {
            this.identity = identity;
            this.contract = contract;
            this.family = family;
        }
    }

    private static final List<Definition> DEFINITIONS;
    private static final Map<String, Definition> SOURCES, CONTRACTS;
    static {
        List<Definition> definitions = new ArrayList<>();
        add(definitions, "malisisdoors:acaciaFenceGate", "malisisdoors:acaciaFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:birchFenceGate", "malisisdoors:birchFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:block_mixer", "malisisdoors:block_mixer", Family.MIXER);
        add(definitions, "malisisdoors:camoFenceGate", "malisisdoors:camoFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:carriage_door", "malisisdoors:carriage_door", Family.BIG_DOOR);
        add(
            definitions,
            "malisisdoors:carriage_door_collisionHelper_CARRIAGE",
            "malisisdoors:carriage_door_collisionHelper_CARRIAGE",
            Family.COLLISION);
        add(definitions, "malisisdoors:curtain_black", "malisisdoors:curtain_black", Family.DOOR);
        add(definitions, "malisisdoors:curtain_blue", "malisisdoors:curtain_blue", Family.DOOR);
        add(definitions, "malisisdoors:curtain_brown", "malisisdoors:curtain_brown", Family.DOOR);
        add(definitions, "malisisdoors:curtain_cyan", "malisisdoors:curtain_cyan", Family.DOOR);
        add(definitions, "malisisdoors:curtain_gray", "malisisdoors:curtain_gray", Family.DOOR);
        add(definitions, "malisisdoors:curtain_green", "malisisdoors:curtain_green", Family.DOOR);
        add(definitions, "malisisdoors:curtain_light_blue", "malisisdoors:curtain_light_blue", Family.DOOR);
        add(definitions, "malisisdoors:curtain_lime", "malisisdoors:curtain_lime", Family.DOOR);
        add(definitions, "malisisdoors:curtain_magenta", "malisisdoors:curtain_magenta", Family.DOOR);
        add(definitions, "malisisdoors:curtain_orange", "malisisdoors:curtain_orange", Family.DOOR);
        add(definitions, "malisisdoors:curtain_pink", "malisisdoors:curtain_pink", Family.DOOR);
        add(definitions, "malisisdoors:curtain_purple", "malisisdoors:curtain_purple", Family.DOOR);
        add(definitions, "malisisdoors:curtain_red", "malisisdoors:curtain_red", Family.DOOR);
        add(definitions, "malisisdoors:curtain_silver", "malisisdoors:curtain_silver", Family.DOOR);
        add(definitions, "malisisdoors:curtain_white", "malisisdoors:curtain_white", Family.DOOR);
        add(definitions, "malisisdoors:curtain_yellow", "malisisdoors:curtain_yellow", Family.DOOR);
        add(definitions, "malisisdoors:darkOakFenceGate", "malisisdoors:darkOakFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:door_acacia", "malisisdoors:door_acacia", Family.DOOR);
        add(definitions, "malisisdoors:door_birch", "malisisdoors:door_birch", Family.DOOR);
        add(definitions, "malisisdoors:door_dark_oak", "malisisdoors:door_dark_oak", Family.DOOR);
        add(definitions, "malisisdoors:door_factory", "malisisdoors:door_factory", Family.FACTORY);
        add(definitions, "malisisdoors:door_jungle", "malisisdoors:door_jungle", Family.DOOR);
        add(definitions, "malisisdoors:door_spruce", "malisisdoors:door_spruce", Family.DOOR);
        add(definitions, "malisisdoors:factory_door", "malisisdoors:factory_door", Family.DOOR);
        add(definitions, "malisisdoors:forcefieldDoor", "malisisdoors:forcefieldDoor", Family.FORCEFIELD);
        add(definitions, "malisisdoors:garage_door", "malisisdoors:garage_door", Family.GARAGE);
        add(definitions, "malisisdoors:iron_sliding_door", "malisisdoors:iron_sliding_door", Family.DOOR);
        add(definitions, "malisisdoors:iron_trapdoor", "malisisdoors:iron_trapdoor", Family.TRAPDOOR);
        add(definitions, "malisisdoors:jail_door", "malisisdoors:jail_door", Family.DOOR);
        add(definitions, "malisisdoors:jungleFenceGate", "malisisdoors:jungleFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:laboratory_door", "malisisdoors:laboratory_door", Family.DOOR);
        add(definitions, "malisisdoors:medieval_door", "malisisdoors:medieval_door", Family.BIG_DOOR);
        add(
            definitions,
            "malisisdoors:medieval_door_collisionHelper_MEDIEVAL",
            "malisisdoors:medieval_door_collisionHelper_MEDIEVAL",
            Family.COLLISION);
        add(definitions, "malisisdoors:mixed_block", "malisisdoors:mixed_block", Family.MIXED);
        add(definitions, "malisisdoors:null", "malisisdoors:custom_door", Family.CUSTOM_DOOR);
        add(definitions, "malisisdoors:player_sensor", "malisisdoors:player_sensor", Family.SENSOR);
        add(definitions, "malisisdoors:rustyHatch", "malisisdoors:rustyHatch", Family.HATCH);
        add(definitions, "malisisdoors:rustyLadder", "malisisdoors:rustyLadder", Family.LADDER);
        add(definitions, "malisisdoors:saloon", "malisisdoors:saloon", Family.DOOR);
        add(definitions, "malisisdoors:shoji_door", "malisisdoors:shoji_door", Family.DOOR);
        add(definitions, "malisisdoors:sliding_trapdoor", "malisisdoors:sliding_trapdoor", Family.TRAPDOOR);
        add(definitions, "malisisdoors:spruceFenceGate", "malisisdoors:spruceFenceGate", Family.FENCE_GATE);
        add(definitions, "malisisdoors:trapdoor_acacia", "malisisdoors:trapdoor_acacia", Family.TRAPDOOR);
        add(definitions, "malisisdoors:trapdoor_birch", "malisisdoors:trapdoor_birch", Family.TRAPDOOR);
        add(definitions, "malisisdoors:trapdoor_dark_oak", "malisisdoors:trapdoor_dark_oak", Family.TRAPDOOR);
        add(definitions, "malisisdoors:trapdoor_jungle", "malisisdoors:trapdoor_jungle", Family.TRAPDOOR);
        add(definitions, "malisisdoors:trapdoor_spruce", "malisisdoors:trapdoor_spruce", Family.TRAPDOOR);
        add(definitions, "malisisdoors:vanishing_block", "malisisdoors:vanishing_block", Family.VANISHING);
        add(
            definitions,
            "malisisdoors:vanishing_block_diamond",
            "malisisdoors:vanishing_block_diamond",
            Family.VANISHING);
        add(definitions, "malisisdoors:wood_sliding_door", "malisisdoors:wood_sliding_door", Family.DOOR);
        add(definitions, "minecraft:fence_gate", "malisisdoors:fence_gate", Family.FENCE_GATE);
        add(definitions, "minecraft:iron_door", "malisisdoors:iron_door", Family.DOOR);
        add(definitions, "minecraft:trapdoor", "malisisdoors:trapdoor", Family.TRAPDOOR);
        add(definitions, "minecraft:wooden_door", "malisisdoors:wooden_door", Family.DOOR);
        Map<String, Definition> sources = new LinkedHashMap<>(), contracts = new LinkedHashMap<>();
        for (Definition definition : definitions) {
            if (sources.put(definition.identity, definition) != null
                || contracts.put(definition.contract, definition) != null)
                throw new IllegalStateException("MalisisDoors内容身份重复");
        }
        DEFINITIONS = Collections.unmodifiableList(definitions);
        SOURCES = Collections.unmodifiableMap(sources);
        CONTRACTS = Collections.unmodifiableMap(contracts);
    }

    private MalisisDoorsContracts() {}

    private static void add(List<Definition> definitions, String identity, String contract, Family family) {
        definitions.add(new Definition(identity, contract, family));
    }

    public static List<Definition> definitions() {
        return DEFINITIONS;
    }

    public static Definition source(String identity) {
        return SOURCES.get(identity);
    }

    public static Definition contract(String contract) {
        return CONTRACTS.get(contract);
    }
}
