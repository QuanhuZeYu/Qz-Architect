package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/**
 * <b>蓝图创建适配器</b>（用户裁定的第六类扩展点）：决定「一片区域怎么读成蓝图」。
 *
 * <p><b>它与状态适配的分工</b>：状态适配（{@code BlueprintStateAdapter}）回答「<b>这一格</b>是什么」，
 * 按内容 ID 索引；创建适配器回答「<b>这片区域怎么读</b>」，不按 ID 索引——它管的是采集口径本身
 * （例如某个模组的多方块结构必须一次读多格才能判定每格形态，或某类世界需要不同的读取来源）。
 * 两者可以叠加：创建适配器内部照样可以走状态适配。</p>
 *
 * <p><b>纯契约</b>：只接收蓝图侧数据（蓝图头 ＋ 两个来源视图），<b>不得</b>出现 {@code net.minecraft}
 * 类型——与其它扩展点同口径（见 {@code AGENTS.md} §设计取向第一条与第二条）。</p>
 *
 * <p><b>返回值语义</b>：返回 {@code null} 表示「本次不由我接管」，注册表会继续问下一个；
 * 返回来源即胜出。想显式拒绝（而不是不接管）应抛 {@link IOException}——那会让整次采集失败并如实报错。</p>
 */
public interface BlueprintCaptureAdapter {

    /**
     * 采集入口。
     *
     * @param header       蓝图头（身份、尺寸、原点）
     * @param states       逐格状态来源（平台侧实现，非空）
     * @param tileEntities 逐格 TE 来源（平台侧实现；可为 {@code null}，表示本次采集不带 TE）
     * @return 采集来源；返回 {@code null} 表示不接管
     * @throws IOException 采集失败或显式拒绝
     */
    QzbpBinaryCodec.CubicCellSource capture(
        BlueprintHeader header,
        DenseBlueprintCellSource.LocalStateSource states,
        DenseBlueprintCellSource.LocalTileEntitySource tileEntities) throws IOException;

    /** 稳定标识，用于诊断输出与重复注册报错（建议 {@code modid:name} 形态）。 */
    String id();
}
