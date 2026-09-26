package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 原版保留身份与真实对象；每次绑定重读，未初始化或对象替换由目录明确拒绝。 */
public final class VanillaIdentities {
    private VanillaIdentities() {}
    public static Map<ContentId, Block> observe() {
        Map<ContentId, Block> result = new LinkedHashMap<>();
        try {
            for (Field field : Blocks.class.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) && Block.class.isAssignableFrom(field.getType())) {
                    result.put(ContentId.parse("minecraft:" + field.getName()), (Block) field.get(null));
                }
            }
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot observe vanilla identities", failure);
        }
        return Collections.unmodifiableMap(result);
    }
}
