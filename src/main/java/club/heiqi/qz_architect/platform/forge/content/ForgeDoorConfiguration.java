package club.heiqi.qz_architect.platform.forge.content;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 生存安装与创造复原共用正式门配置投影；字段缺省保留调用方准备的宿主值，false 和 0 仍覆盖来源。 */
public final class ForgeDoorConfiguration {

    private ForgeDoorConfiguration() {}

    public static void write(NBTTagCompound tag, SemanticValue state) {
        flag(tag, state, "door_centered", "centered");
        text(tag, state, "door_movement", "movement");
        number(tag, state, "door_opening_time", "openingTime", 6);
        text(tag, state, "door_sound", "sound");
        flag(tag, state, "door_redstone", "redstone");
        flag(tag, state, "door_double_door", "doubleDoor");
        number(tag, state, "door_auto_close_time", "autoCloseTime", 0);
    }

    private static void flag(NBTTagCompound tag, SemanticValue state, String field, String key) {
        if (SemanticFields.get(state, field) != null) tag.setBoolean(key, SemanticFields.flag(state, field));
    }

    private static void text(NBTTagCompound tag, SemanticValue state, String field, String key) {
        String value = SemanticFields.text(state, field);
        if (value != null) tag.setString(key, value);
    }

    private static void number(NBTTagCompound tag, SemanticValue state, String field, String key, int fallback) {
        if (SemanticFields.get(state, field) != null) tag.setInteger(key, SemanticFields.integer(state, field, fallback));
    }
}
