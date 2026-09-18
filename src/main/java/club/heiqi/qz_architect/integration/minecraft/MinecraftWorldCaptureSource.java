package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.world.World;

/**
 * 平台侧：把 MC 世界的<b>一格</b>读成蓝图状态与 TE 字节——服务端捕获与客户端本地捕获共用的唯一实现。
 *
 * <p><b>为什么要有这个类</b>：此前两处调用方（{@code ServerBlueprintCaptureManager} 与
 * {@code ClientBlueprintCaptureController}）各自持有一份<b>逐字重复</b>的匿名实现，只有「世界对象 ＋
 * 两个读取器 ＋ 区域原点」不同。重复本身不只是啰嗦：创建侧要接扩展点（用户裁定的第六类扩展点，
 * 见 {@code AGENTS.md} §设计取向第二条）时，两处各改一遍就会漂移。</p>
 *
 * <p><b>坐标语义刻意不统一</b>：两端对「局部坐标 → 世界坐标」的口径不同——服务端只做 int 溢出检查，
 * 客户端还会校验局部坐标落在区域范围内（越界抛 {@code IndexOutOfBoundsException}）。收拢实现时
 * <b>不能顺手统一</b>（那会改变行为），因此映射由调用方以 {@link LocalToWorld} 传入；本类只负责
 * 「先映射、再读」。这条差异是搬迁时逐字保留下来的，不是遗留物。</p>
 *
 * <p><b>为什么不是"一个类实现两个接口"</b>：{@code LocalStateSource.get} 与 {@code LocalTileEntitySource.get}",
 * 是<b>同名不同返回类型</b>的方法，Java 不允许一个类同时实现（本类首版就栽在这里，编译期直接报重复方法），",
 * 因此暴露 {@link #stateSource()} 与 {@link #tileEntitySource()} 两个视图；构造入口仍是一个。</p>",
 *",
 * <p><b>读取器用函数式接口而不是具体适配器类</b>：调用方传 {@code LegacyBlockStateAdapter::read} 与
 * {@code MinecraftTileEntityDataAdapter::capture}，本类不绑死具体实现；同包用例可注入桩来验证
 * 「映射与转发」这段搬迁逻辑（真实方块读取在纯 JVM 里需要方块注册表，测不了）。</p>
 */
public final class MinecraftWorldCaptureSource {

    /** 读一格方块状态（通常是 {@code LegacyBlockStateAdapter::read}）。 */
    public interface StateReader {

        BlueprintState read(World world, int x, int y, int z) throws IOException;
    }

    /** 采集一格 TE（通常是 {@code MinecraftTileEntityDataAdapter::capture}）。 */
    public interface TileEntityReader {

        TileEntityData capture(World world, int x, int y, int z) throws IOException;
    }

    /**
     * 局部坐标 → 世界坐标。
     *
     * <p>两端语义不同（见类注释），故由调用方给：服务端传 {@code Math.toIntExact(min + local)}，
     * 客户端传带区域范围检查的版本。</p>
     */
    public interface LocalToWorld {

        int x(long localX);

        int y(long localY);

        int z(long localZ);
    }

    private final DenseBlueprintCellSource.LocalStateSource stateSource;
    private final DenseBlueprintCellSource.LocalTileEntitySource tileEntitySource;

    public MinecraftWorldCaptureSource(
        final World world,
        final StateReader stateReader,
        final TileEntityReader tileEntityReader,
        final LocalToWorld coordinates) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(stateReader, "stateReader");
        Objects.requireNonNull(tileEntityReader, "tileEntityReader");
        Objects.requireNonNull(coordinates, "coordinates");
        // 两个接口的 get(long,long,long) 同名不同返回类型，Java 不允许一个类同时实现 ⇒
        // 用两个**来源视图**暴露，构造入口仍是一个（坐标映射只有一份，收拢目标不变）
        this.stateSource = new DenseBlueprintCellSource.LocalStateSource() {

            @Override
            public BlueprintState get(long x, long y, long z) throws IOException {
                return stateReader.read(world, coordinates.x(x), coordinates.y(y), coordinates.z(z));
            }
        };
        this.tileEntitySource = new DenseBlueprintCellSource.LocalTileEntitySource() {

            @Override
            public TileEntityData get(long x, long y, long z) throws IOException {
                return tileEntityReader.capture(world, coordinates.x(x), coordinates.y(y), coordinates.z(z));
            }
        };
    }

    /** 蓝图状态来源；调用方把它与 {@link #tileEntitySource()} 一起交给 {@code DenseBlueprintCellSource}。 */
    public DenseBlueprintCellSource.LocalStateSource stateSource() {
        return stateSource;
    }

    /** TE 字节来源。 */
    public DenseBlueprintCellSource.LocalTileEntitySource tileEntitySource() {
        return tileEntitySource;
    }
}
