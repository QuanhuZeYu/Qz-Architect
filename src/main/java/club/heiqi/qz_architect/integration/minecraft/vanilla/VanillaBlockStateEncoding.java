package club.heiqi.qz_architect.integration.minecraft.vanilla;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/**
 * 原版 1.7.10 的唯一命名状态格式。
 *
 * <p>{@code @1} 只持久化显式命名的语义属性，metadata 仅作为平台观察输入、状态族内部编码与恢复输出，
 * 不再作为可独立读写的持久属性。旧 {@code @0} 裸 metadata 蓝图没有读取路径，只会得到“请重新捕获蓝图”。</p>
 */
public final class VanillaBlockStateEncoding {
    public static final SchemaRef SCHEMA =
        new SchemaRef(ContentId.parse("qz_architect:vanilla_1_7_10_block_state"), 1);

    private VanillaBlockStateEncoding() {}
}
