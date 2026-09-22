package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * 在 Minecraft NBT 与平台无关的 TileEntity bytes 之间转换。
 *
 * <p><b>限额按每次调用从运行态读取</b>（{@link ServerPlacementConfig} 的 {@code static volatile} 字段）：
 * 本类不把 {@code maxNbtDepth} / {@code maxDecompressedBytes} 存进字段。原因见该类 javadoc 的读取契约
 * ——存字段 = 构造期固化 = 指令改值后继续用旧值，把已经生效的改动静默变成「需重启」（用户 2026-09-17
 * 裁定：配置真源在运行内存，改完立即生效）。构造器仍接受显式值，用于需要「一次调用内一致」或测试固定的
 * 场景；显式值只作用于<b>本次构造的那一个实例</b>，不改变运行态。</p>
 *
 * <p><b>但写出预算不因此只由实例说了算</b>：{@link #storageByteBudget} 里的 wire / 存储上限是<b>本端
 * 运行态</b>的值——写出的字节必须能被本端 QZBP 读回，这条约束与"实例想把上限钉成多少"无关。因此固定
 * 限额实例的写出预算是 {@code min(运行态 wire 上限, 实例解码上限)}（独立审查实测：运行态 wire 改成 300 后，
 * 固定 {@code (16, 4096)} 的实例对 2045 字节载荷同样拒收）。举例（本端两键取出厂默认）：</p>
 * <ul>
 *   <li>无参实例：{@code min(1 MiB, 4 MiB)} = 1 MiB，被 {@code maxTileEntityPayloadBytes} 绑住；</li>
 *   <li>固定 {@code (16, 2048)}：{@code min(1 MiB, 2048)} = 2048，被<b>构造器给的那个值</b>绑住
 *       （它不是配置键，所以报错不能说"两键的较小者"）；</li>
 *   <li>固定 {@code (16, 8 MiB)}：{@code min(1 MiB, 8 MiB)} = 1 MiB，仍被运行态 wire 键绑住；</li>
 *   <li><b>无参实例 + 运行态把解码键调到比 wire 键更小</b>：被运行态<b>解码键</b>绑住——无参实例根本没有
 *       构造期限额，报错不得说成"本实例的固定解码上限"（来源由 {@link EffectiveLimits} 显式带出，
 *       不从限额值反推；独立审查实测过这条误判）。</li>
 * </ul>
 *
 * <p><b>模组知识走 {@link TileEntityCodecs} 扩展点，不变量留在本类</b>（用户裁定②）：某个实体 id
 * 的字段级处理（版本迁移、净化不该复制的字段、补 {@code writeToNBT} 漏掉的信息）只有模组自己知道，
 * 因此交给按实体 id 索引的插件；而<b>字节封装、限额（字节 + 嵌套深度）、尾随字节与实体 id 校验一律
 * 留在本类</b>——它们是对不可信输入的裁决，外包出去等于把数据安全防线交给插件（见
 * {@link TileEntityCodec} 的类注释）。无人接管时逐位等于原版行为（回归用例固定）。</p>
 *
 * <p><b>两个方向都判限额，且写出侧取「本端存储上限」与「本次解码上限」的较小者</b>：读入侧在把字节交给
 * 插件之前判
 * （{@link #decodeWithin}），采集与变换侧在把 payload 落成蓝图之前判（{@link #encodeForStorage}、
 * {@link #transformSkull}）——少了写出侧那一半，插件能造出<b>本端读不回</b>的档案（独立审查实测过：
 * 插件产出 6 MB payload 被原样接受）。而写出侧若只按解压上限判，(1 MiB, 4 MiB] 区间仍会「采得下、
 * 读不回」（wire 上限由 {@code QzbpBinaryCodec} 判），因此 {@link #storageByteBudget} 取两者较小者。</p>
 *
 * <p><b>规范形态</b>：读入路径为"限额 + 结构校验 → {@link #canonical}"，因此比较（{@code matches}）
 * 与恢复（{@code apply}）看到的是同一形态；<b>坐标始终由核心在解析之后写入</b>，插件改写不了目标格。
 * 但这条路径<b>不是唯一解 NBT 的地方</b>，同一份 payload 在三处口径不同：</p>
 * <ul>
 *   <li>{@link #transformSkull}（语义变换）：过限额，<b>也过</b>插件规范形态（它复用的
 *       {@link #decodeWithin} 末尾就是 {@link #canonical}，因此插件的 {@code onApply} 在这条路径上
 *       确实会被调用——此前注释写成"不过"，与实现相反，独立审查用注入探针实测纠正）；差别只在
 *       产出：变换结果会被重新编码并<b>再过一次预算</b>后落成 payload；</li>
 *   <li>{@code PlacementItemCostResolver.decodeTileEntity}（计价）：<b>两样都不过</b>，成立前提是
 *       放置作业同格先校验再计价（见该方法的注释）；</li>
 *   <li>本类的读入路径：两样都过。</li>
 * </ul>
 */
public final class MinecraftTileEntityDataAdapter {

    /**
     * 运行态解码与深度上限的<b>来源描述</b>（静态路径与无参实例共用同一套说法）。
     *
     * <p>带上具体值的理由：报错的两条判据（存储上限 / 解码上限）用的是同一个"值 + 来源"形状
     * （{@code name (value)}），读入侧的消息才对得上——此前静态路径只给键名，消息里读入侧的判据段
     * 与写出侧不同形，断言与读者都要分辨两种写法。值在拼消息处补上（{@code name + " (" + value + ")"}）。</p>
     */
    static final String RUNTIME_DEPTH_LIMIT_NAME = "maxNbtDepth";

    static final String RUNTIME_DECODE_LIMIT_NAME = "maxDecompressedTileEntityPayloadBytes";

    private final club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry<TileEntityCodec> boundCodecs;
    private final int fixedWireBytes;
    private final int fixedMaxNbtDepth;
    private final int fixedMaxDecompressedBytes;

    /** 每次调用实时读运行态的适配器（仓内生产路径默认用这个）。 */
    public MinecraftTileEntityDataAdapter() {
        this.boundCodecs = null;
        this.fixedWireBytes = 0;
        this.fixedMaxNbtDepth = 0;
        this.fixedMaxDecompressedBytes = 0;
    }

    /**
     * 固定限额的适配器：<b>解码方向</b>（深度与字节）的所有调用都用给定值，不随运行态改值而变。
     *
     * <p><b>写出方向的字节预算例外，且必须例外</b>：{@link #storageByteBudget} 还要与<b>本端运行态的
     * wire / 存储上限</b>取较小者——写出的字节由本端 QZBP 读回，运行态 wire 上限是读回侧的硬约束，
     * 实例把它"钉高"只会产出本端读不回的档案。因此 {@code maxDecompressedBytes} 是写出预算的<b>上界</b>，
     * 实际预算是它与运行态 wire 上限的较小者（独立审查实测：运行态 wire=300 时，固定 {@code (16, 4096)}
     * 的实例拒收 2045 字节载荷）；反过来，这个值<b>低于</b>运行态 wire 上限时它自己就是写出预算
     * （例：{@code (16, 2048)} ⇒ 预算 2048），此时报错点名的是"本实例的固定解码上限"而不是配置键。</p>
     *
     * @param maxNbtDepth          NBT 嵌套深度上限（≥1）
     * @param maxDecompressedBytes 解码方向的单条 TE payload 字节上限（≥1）；写出方向取它与运行态
     *                             wire 上限的较小者
     * @throws IllegalArgumentException 任一参数小于 1
     */
    public MinecraftTileEntityDataAdapter(int maxNbtDepth, int maxDecompressedBytes) {
        this(maxNbtDepth, maxDecompressedBytes, 0, null);
    }

    MinecraftTileEntityDataAdapter(int maxNbtDepth, int maxDecompressedBytes, int wireBytes,
        club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry<TileEntityCodec> codecs) {
        this.fixedWireBytes = wireBytes;
        this.boundCodecs = codecs;
        if (maxNbtDepth < 1) {
            throw new IllegalArgumentException("maxNbtDepth must be at least 1");
        }
        if (maxDecompressedBytes < 1) {
            throw new IllegalArgumentException("maxDecompressedBytes must be at least 1");
        }
        this.fixedMaxNbtDepth = maxNbtDepth;
        this.fixedMaxDecompressedBytes = maxDecompressedBytes;
    }

    public ComponentData capture(World world, int x, int y, int z) throws IOException {
        Objects.requireNonNull(world, "world");
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            return null;
        }
        NBTTagCompound nbt = new NBTTagCompound();
        tileEntity.writeToNBT(nbt);
        removeCoordinates(nbt);
        return encodeForStorage(applyCaptureCodec(nbt, codecLookup()));
    }

    /**
     * 采集期封装：编码后<b>按本实例生效的限额裁决</b>，超限抛 {@link MalformedBlueprintException}。
     *
     * <p><b>为什么采集侧也要判</b>：限额是对"会被存储、会被另一端读回"的数据的裁决，不是只对读入
     * 的裁决。少了这一步，插件（或一个特别大的实体）能造出<b>本端读不回</b>的蓝图——用户拿到的
     * 是一份注定放不下的档案，而错误在采集时本可立刻报出（与受理期尺寸预检同一取向：不产出注定
     * 被拒的废件）。包内可见以便同包用例直接压这条不变量。</p>
     *
     * <p><b>字节预算用 {@link #effectiveLimits()} 加 {@link #storageByteBudget}</b>：深度与解压上限取
     * 本实例生效值（固定实例即构造期给定值，此前采集侧直接读运行态、与契约相反，独立审查实测过：
     * 固定 1 MiB 的实例报的是运行态 4 MiB）；wire / 存储上限只能取运行态——它是读回侧的实际约束，
     * 见构造器 javadoc。</p>
     *
     * <p><b>已知代价（如实登记）</b>：本端限额可能<b>低于</b>目标端的限额（各自运行态配置），因此
     * 一次"本端拒、对端本可接受"的采集会被拦下。取舍是"宁可早报错，也不产出本端读不回的文件"；
     * 需要跨端放宽时，调大本端限额即可（配置真源在运行态，改完即生效）。</p>
     */
    ComponentData encodeForStorage(NBTTagCompound nbt) throws IOException {
        byte[] payload = encode(nbt);
        EffectiveLimits limits = effectiveLimits();
        // 运行态 wire 上限只读一次：预算与"被谁绑住"必须来自同一次读取，否则并发改值时会报出自相矛盾的文案
        //（独立审查的竞态探针实测：27,025 次尝试里 5,643 次出现"limit of 1048576 (bound by … (2097152))"）
        int wireLimit = fixedWireBytes > 0 ? fixedWireBytes : ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        // 深度上限同样按来源报：固定实例/调用方给的值不是配置键（独立审查实测过漏传这一处的后果——
        // 写出侧报 "bound by maxNbtDepth (8)" 而运行态该键是 16）
        requireWithinStorageBudget(payload, limits.depth, storageByteBudget(wireLimit, limits),
            bindingLimit(wireLimit, limits), limits.depthBinding());
        return new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, payload);
    }

    /**
     * 写出侧的字节预算：<b>运行态 wire / 存储上限与解码字节上限取较小者</b>。
     *
     * <p>当前 QZBP wire 的 TE payload <b>未压缩</b>，同一份字节因此同时受两个键约束：读回时的
     * wire 上限 {@code maxTileEntityPayloadBytes}（默认 1 MiB，由 {@code QzbpBinaryCodec} 判）
     * 与解码时的解压上限 {@code maxDecompressedTileEntityPayloadBytes}（默认 4 MiB，由本类判）。
     * 只按后者判会让 (1 MiB, 4 MiB] 区间的 payload「<b>采得下、读不回</b>」——独立审查用探针实测
     * 1,052,710 字节正是这种情形（采集与 {@code validate} 都放行，落盘后读回被拒）。</p>
     *
     * <p><b>两个取值的来源刻意不同</b>：{@code limits.bytes} 由 {@link #effectiveLimits()} 给（固定限额
     * 实例给构造期值、无参实例给运行态解码键），wire 上限<b>只能</b>读运行态——它是本端读回侧的硬约束，
     * 实例给不了更高保证。</p>
     *
     * <p><b>wire 上限由调用方读一次后传进来</b>：{@link #storageByteBudget} 与
     * {@link #bindingLimit} 必须基于<b>同一次</b>读取，否则并发改值（指令改运行态即生效）时会报出
     * "预算 1048576 / 绑定项 2097152" 这类自相矛盾的文案——独立审查的竞态探针实测过。</p>
     *
     * <p><b>这条约定的防线边界（如实登记，勿高估）</b>：自动化用例只能压到本方法体与
     * {@link #bindingLimit} 内部——单线程下"调用点重读"取到的是同一个值、文案依旧自洽，因此不可能被
     * 单线程断言分辨；只有并发窗口里才会重现矛盾文案（独立审查的对照：调用点重读的变异下 40 万次尝试里
     * 出现 58 条矛盾文案，基线 0 条）。"读取点唯一"因此由<b>结构事实 + 代码审查</b>保证，
     * 不冒充自动化防线；将来新增第二个写出调用点时，必须复用同一次读取的返回值。</p>
     *
     * <p><b>为什么要把"被谁绑住"也报出来</b>：预算可能是运行态 wire 键、运行态解码键，也可能是固定实例
     * 构造器给的值——三者中只有前两者是运维能调的键。曾经两次写错这条文案：先是恒写"两键的 min"（对固定
     * 实例是假话），改成按 {@code limits[0] > 0} 反推来源后又把<b>无参实例 / 静态变换路径</b>误判成固定实例
     * （运行态深度恒为正，那个判据分不开两者；独立审查实测：运行态 wire=8 MiB / decode=1 MiB 时，无参实例
     * 的报错指向"本实例的固定解码上限"这个不存在的旋钮）。因此来源现在由 {@link EffectiveLimits} 显式带出，
     * 见 {@link #bindingLimit(int, EffectiveLimits)}。</p>
     *
     * @param wireLimit 本次调用读取到的运行态 wire / 存储上限（由调用方读一次后传入，见上文）
     * @param limits    本次调用生效的限额（含来源，见 {@link EffectiveLimits}）
     * @return 本次写出允许的最大字节数
     */
    static int storageByteBudget(int wireLimit, EffectiveLimits limits) {
        return Math.min(wireLimit, limits.bytes);
    }

    /**
     * 写出预算<b>被谁绑住</b>的来源描述，直接进报错文案。
     *
     * <p>三个来源如实区分。<b>判据与文案共用同一次读取</b>：{@code wireLimit} 由调用方读一次后传进来，
     * 因此不存在"预算取一次、绑定项再取一次"造成的自相矛盾文案（独立审查的竞态探针实测过：两次独立读取时
     * 27,025 次尝试里 5,643 次报出"预算 1048576 / 绑定项 2097152"）。该约定的防线边界见
     * {@link #storageByteBudget(int, EffectiveLimits)}：单线程用例压不到"调用点重读"，别把它当成已覆盖。</p>
     * <ul>
     *   <li>运行态 wire 键更小 ⇒ {@code maxTileEntityPayloadBytes}；</li>
     *   <li>运行态解码键更小（<b>无参实例与静态变换路径都会落到这里</b>）⇒
     *       {@code maxDecompressedTileEntityPayloadBytes}——它同样是配置键，不是"实例固定值"；</li>
     *   <li>固定限额实例的解码上限更小 ⇒ 点名<b>构造器</b>（它不是任何配置键，运维没有这个旋钮）。</li>
     * </ul>
     *
     * <p>两键相等时点名两侧（照任一侧调大都不会立刻改变预算，必须说清这一点）。</p>
     */
    static String bindingLimit(int wireLimit, EffectiveLimits limits) {
        // 预算由哪个下限产生（两值相等时两者都成立，故并列报出）
        String byteSource = limits.bytesBinding();
        if (limits.bytes < wireLimit) {
            return byteSource;
        }
        if (limits.bytes == wireLimit) {
            return "maxTileEntityPayloadBytes (" + wireLimit + ") and " + byteSource
                + " — both are " + wireLimit + "; raising either one alone does not raise the budget";
        }
        return "maxTileEntityPayloadBytes (" + wireLimit + ")";
    }

    /**
     * 判定目标格<b>当前实体</b>是否已经是 payload 的规范形态。
     *
     * <p><b>两侧口径刻意不同</b>：payload 侧过 {@link #canonical}（插件读入期处理），世界侧取原样
     * {@code writeToNBT}。<b>不</b>把世界侧也过一遍插件的理由：规范形态的定义是"世界应该长成的样子"
     * ——{@code apply} 写入的就是规范形态，所以"世界 == canonical(payload)"才是正确判据；反过来把
     * 世界侧也规范化，会让"规范化后再规范化结果不同"的实现（非幂等迁移）判出假失败。</p>
     */
    public boolean matches(World world, int x, int y, int z, ComponentData data) throws IOException {
        if (data == null) {
            return world.getTileEntity(x, y, z) == null;
        }
        TileEntity current = world.getTileEntity(x, y, z);
        if (current == null) {
            return false;
        }
        NBTTagCompound currentNbt = new NBTTagCompound();
        current.writeToNBT(currentNbt);
        removeCoordinates(currentNbt);
        return currentNbt.equals(decode(data));
    }

    /**
     * 失败诊断摘要：payload <b>规范形态</b>的一行文本（<b>只在失败时调用</b>）。
     *
     * <p>与 {@link #matches} 共用同一口径——payload 侧过 {@link #canonical}、随后剔除坐标键——
     * 否则"比对说不相等"与"摘要说看起来一样"会同时出现在一条回执里，玩家无从判断该信哪个。
     * 世界侧不走插件（理由见 {@link #matches} 的说明），这里同样不走过。</p>
     *
     * @param data 蓝图侧的实体载荷；null 表示该格没有实体
     * @return 一行摘要；null 表示没有实体
     * @throws IOException 载荷损坏（调用方按"摘要未采集"处理，不得丢掉根因）
     */
    public String describe(ComponentData data) throws IOException {
        if (data == null) {
            return null;
        }
        return summarize(decode(data));
    }

    /**
     * 失败诊断摘要：目标格<b>当前</b>实体的一行文本（<b>只在失败时调用</b>）。
     *
     * @param world 世界
     * @param x     X
     * @param y     Y
     * @param z     Z
     * @return 一行摘要；null 表示该格没有实体
     */
    public String describe(World world, int x, int y, int z) {
        TileEntity current = world.getTileEntity(x, y, z);
        if (current == null) {
            return null;
        }
        NBTTagCompound nbt = new NBTTagCompound();
        current.writeToNBT(nbt);
        removeCoordinates(nbt);
        return summarize(nbt);
    }

    /**
     * 实体 id + 内容文本。
     *
     * <p>带 id 是因为<b>换了一种实体</b>与<b>同一种实体内容不同</b>是两类故障；只给内容文本时
     * 玩家要从一长串 NBT 里自己找这点差别。内容用 NBT 自身的标准文本，不用任何异常的
     * {@code toString}——后者是栈信息，不是状态摘要。</p>
     */
    private static String summarize(NBTTagCompound nbt) {
        String entityId = nbt.getString("id");
        String body = nbt.toString();
        return entityId.isEmpty() ? body : entityId + "#" + body;
    }

    /**
     * 当前宿主状态是否声明方块实体。只报告事实，不决定缺少载荷是否拒绝。
     * 调用者仍须先校验载荷限额；不缓存此查询，也不捕获宿主回调异常。
     */
    public boolean hasTileEntity(LegacyBlockStateAdapter.ResolvedState state) {
        return state.getBlock().hasTileEntity(state.getMetadata());
    }

    public void validate(ComponentData data) throws IOException {
        if (data != null) {
            decode(data);
        }
    }

    /**
     * 把 payload 的规范形态写回目标格。
     *
     * <p><b>坐标由核心写</b>：{@code x / y / z} 在解析（含插件读入期处理）之后由本方法写入，插件
     * 改写不了目标格——否则"插件的字段处理"就变成了"把实体搬到别处"。</p>
     */
    public boolean apply(World world, int x, int y, int z, ComponentData data) throws IOException {
        if (data == null) {
            if (world.getTileEntity(x, y, z) != null) {
                world.removeTileEntity(x, y, z);
            }
            return true;
        }
        NBTTagCompound nbt = decode(data);
        nbt.setInteger("x", x);
        nbt.setInteger("y", y);
        nbt.setInteger("z", z);
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            tileEntity = TileEntity.createAndLoadEntity(nbt);
            if (tileEntity == null) {
                return false;
            }
            world.setTileEntity(x, y, z, tileEntity);
        } else {
            tileEntity.readFromNBT(nbt);
            tileEntity.validate();
        }
        tileEntity.markDirty();
        // 写调用正常完成即成功；matches 保留给显式查询，不在放置后回读校验。
        return true;
    }

    /**
     * 头颅朝向的语义变换（唯一的原版 TE 特例，也是第三条 NBT 解码路径）。
     *
     * <p><b>口径（独立审查实测纠正过一次）</b>：本路径复用 {@link #decodeWithin}，因此
     * <b>既</b>判限额（字节 + 深度 + 尾随）<b>也</b>执行插件读入期处理（{@link #canonical}，
     * 即 {@code TileEntityCodec.onApply}）。也就是说"变换不做 schema 迁移"这个曾经写在注释里的
     * 说法与实现相反：插件若在 {@code onApply} 里迁移 schema，变换路径同样会迁移。要求不变——
     * 钩子必须<b>确定且幂等</b>（同一 payload 重复经过得到同一结果）。
     * 产出侧额外做一件事：<b>需要改写时</b>重新编码后过一次写出预算，避免变换把 payload 推出限额；
     * 两个提前返回分支（无需变换 / 目标与源相同）返回的是<b>刚过完读入限额的原 payload</b>，
     * 不再重复判定。</p>
     */
    static ComponentData transformSkull(ComponentData data, Integer sourceRotation, Integer targetRotation) throws IOException {
        return new MinecraftTileEntityDataAdapter().transformSkullBound(data, sourceRotation, targetRotation);
    }

    ComponentData transformSkullBound(
        ComponentData data,
        Integer sourceRotation,
        Integer targetRotation) throws IOException {
        if (data == null) {
            throw new IOException("Skull transform requires TileEntity NBT");
        }
        // 静态入口没有实例字段可用，故显式取一次运行态值；与实例路径同源同语义
        EffectiveLimits fixed = effectiveLimits();
        int[] limits = new int[] { fixed.depth, fixed.bytes };
        NBTTagCompound nbt = decodeWithin(data, limits[0], limits[1],
            RUNTIME_DEPTH_LIMIT_NAME + " (" + limits[0] + ")",
            RUNTIME_DECODE_LIMIT_NAME + " (" + limits[1] + ")", codecLookup());
        if (!nbt.hasKey("id", 8) || !"Skull".equals(nbt.getString("id"))
            || !nbt.hasKey("SkullType", 1) || !nbt.hasKey("Rot", 1)) {
            throw new IOException("Skull TileEntity NBT is missing its canonical fields");
        }
        int skullType = nbt.getByte("SkullType") & 255;
        int rotation = nbt.getByte("Rot") & 255;
        if (skullType > 4) {
            throw new IOException("Skull TileEntity NBT has an invalid type");
        }
        if (sourceRotation == null) {
            if (targetRotation != null) throw new IOException("Wall skull cannot transform into a floor skull");
            return data;
        }
        int expectedSource = sourceRotation.intValue();
        if (expectedSource < 0 || expectedSource > 15 || rotation != expectedSource) {
            throw new IOException("Skull semantic yaw does not match TileEntity rotation");
        }
        if (targetRotation == null) throw new IOException("Floor skull cannot transform into a wall skull");
        int target = targetRotation.intValue();
        if (target < 0 || target > 15) throw new IOException("Skull target rotation is outside 0..15");
        if (target == expectedSource) return data;
        nbt.setByte("Rot", (byte) target);
        // 变换产出的 payload 同样要过预算：少了这一步，插件（onApply 在这条路径上确实会被调用，
        // 见方法注释）或字段长度变化都能造出本端读不回的结果（独立审查实测：注入 5 MB 后直接落成
        // payload，超限却无人拦）。
        byte[] payload = encode(nbt);
        // 本方法是静态入口，取到的一定是运行态值：来源显式为"非固定实例"；wire 上限同样只读一次
        EffectiveLimits effective = new EffectiveLimits(limits[0], limits[1], false);
        int wireLimit = fixedWireBytes > 0 ? fixedWireBytes : ServerPlacementConfig.getMaxTileEntityPayloadBytes();
        requireWithinStorageBudget(payload, effective.depth, storageByteBudget(wireLimit, effective),
            bindingLimit(wireLimit, effective), effective.depthBinding());
        return new ComponentData(data.getId(), data.getSchema(), data.getSourceFormat(), payload);
    }

    private static byte[] encode(NBTTagCompound nbt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * 本实例生效的限额：无参构造（生产路径）时每次调用实时读运行态，固定实例读构造期给定值。
     *
     * <p><b>每次调用各读一次</b>：不存在"同一次校验内冻结"的语义，也不该有——用户口径是改内存
     * 即生效，同一作业的前后两次调用取到不同限额是<b>预期行为</b>（设计稿 §4.3）。需要"一次调用内
     * 一致"的调用方自己取一次并向下传（见 {@link #validate(ComponentData, int, int)}）。</p>
     *
     * @return 本次调用生效的限额及来源
     */
    private EffectiveLimits effectiveLimits() {
        if (fixedMaxNbtDepth > 0 && fixedMaxDecompressedBytes > 0) {
            return new EffectiveLimits(fixedMaxNbtDepth, fixedMaxDecompressedBytes, true);
        }
        return new EffectiveLimits(DecodeLimits.current(), false);
    }

    /**
     * 验证接缝：把本实例生效的限额（含来源）交给测试源。
     *
     * <p><b>它是对 {@link #effectiveLimits()} 的直接委托，不含第二份构造逻辑</b>——测试要压的两条不变量是
     * "预算与绑定项必须用同一个传入值、不得内部重读运行态"与"接缝口径与生产一致"；后者若靠另写一份构造
     * 逻辑就永远测不出偏差（独立审查实测：把接缝改成返回硬编码或口径写反，全量用例一律不响应）。
     * 包内可见、只给同包用例用；生产调用方一律走 {@link #encodeForStorage}。</p>
     *
     * @return 本实例本次调用生效的限额及来源
     */
    EffectiveLimits effectiveLimitsForTest() {
        return effectiveLimits();
    }

    private NBTTagCompound decode(ComponentData data) throws IOException {
        EffectiveLimits limits = effectiveLimits();
        return decodeWithin(data, limits.depth, limits.bytes, limits.depthBinding(), limits.bytesBinding(), codecLookup());
    }

    /**
     * 本次调用生效的限额<b>以及它的来源</b>。
     *
     * <p><b>为什么来源必须显式带出来</b>：报错要点名"被哪个上限绑住"，而"是不是构造期固定"这件事
     * <b>不能</b>从限额值反推——运行态路径下深度同样恒为正（默认 16、schema 下限 1），因此曾出现
     * 「无参实例（=生产路径）在运行态解码上限更小时，报错称那是"本实例的固定解码上限"」这种指向不存在的
     * 旋钮的文案（独立审查用探针把运行态调成 wire=8 MiB / decode=1 MiB 复现）。这里把来源作为字段带出来，
     * 判据与文案共用同一个事实。</p>
     */
    static final class EffectiveLimits {

        private final int depth;
        private final int bytes;
        private final boolean fixedInstance;

        /**
         * 深度上限的来源描述：固定实例点名构造器，运行态路径点名 {@code maxNbtDepth} 配置键。
         *
         * <p>来源不可从限额值反推（运行态深度默认 16、固定实例也可能恰好给 16），因此与 {@link #bytes}
         * 一样显式带出。</p>
         */
        String depthBinding() {
            return fixedInstance
                ? "the adapter's fixed depth limit (" + depth + " levels per instance)"
                : "maxNbtDepth (" + depth + ")";
        }

        /** 字节上限的来源描述（不含 wire 键那一层，那由 {@link #bindingLimit(int, EffectiveLimits)} 决定）。 */
        private String bytesBinding() {
            return fixedInstance
                ? "the adapter's fixed decode limit (" + bytes + " bytes per instance)"
                : "maxDecompressedTileEntityPayloadBytes (" + bytes + ")";
        }

        private EffectiveLimits(int depth, int bytes, boolean fixedInstance) {
            this.depth = depth;
            this.bytes = bytes;
            this.fixedInstance = fixedInstance;
        }

        private EffectiveLimits(int[] runtimeLimits, boolean fixedInstance) {
            this(runtimeLimits[0], runtimeLimits[1], fixedInstance);
        }
    }

    /**
     * 按<b>显式</b>限额校验并解析：用于「同一格内校验与比较/恢复必须同阈值」的调用方
     * （放置作业按格取一次运行态值后向下传）。
     *
     * @param data                 待校验的 TileEntity NBT
     * @param maxNbtDepth          NBT 嵌套深度上限
     * @param maxDecompressedBytes 单条 payload 字节上限
     * @throws IOException 超限或结构不合法
     */
    public void validate(ComponentData data, int maxNbtDepth, int maxDecompressedBytes) throws IOException {
        if (data != null) {
            // 两个限额由调用方给定，它们既不是配置键的值、也不是构造期固定值，报错必须如实点名这一点
            decodeWithin(data, maxNbtDepth, maxDecompressedBytes,
                "the per-call depth limit (" + maxNbtDepth + " levels, passed by the caller)",
                "the per-call decode limit (" + maxDecompressedBytes + " bytes, passed by the caller)", codecLookup());
        }
    }

    /**
     * 受限解码：先把 payload 字节总量压入解压后字节上限（当前 QZBP wire 的 TE payload 为
     * 未压缩 NBT，上限即为 payload 长度；若未来 wire 引入压缩，此处在解压流上逐段计数），
     * 再做嵌套深度扫描，最后交给原版解析器。超限抛 {@link MalformedBlueprintException}。
     *
     * @param data                 待解码载荷
     * @param maxNbtDepth          本次生效的嵌套深度上限
     * @param maxDecompressedBytes 本次生效的字节上限
     * @param depthBinding         深度上限的来源描述（进报错文案）
     * @param bytesBinding         字节上限的来源描述（进报错文案）
     * @return 规范形态的实体 NBT
     * @throws IOException 超限、结构不合法或插件拒绝
     */
    public static boolean supports(ComponentData data) {
        return data != null && ComponentData.BLOCK_ENTITY.equals(data.getId())
            && ComponentData.MINECRAFT_1_7_10_NBT.equals(data.getSchema());
    }

    private java.util.function.Function<String, TileEntityCodec> codecLookup() {
        return boundCodecs == null ? TileEntityCodecs::lookup : boundCodecs::lookup;
    }

    private static NBTTagCompound decodeWithin(ComponentData data, int maxNbtDepth, int maxDecompressedBytes,
        String depthBinding, String bytesBinding, java.util.function.Function<String, TileEntityCodec> codecs) throws IOException {
        if (!supports(data)) throw new IOException("Unsupported block entity component schema");
        byte[] payload = data.getPayload();
        requireWithinDecodeLimit(payload, maxNbtDepth, maxDecompressedBytes, depthBinding, bytesBinding);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        NBTTagCompound nbt = CompressedStreamTools.read(input);
        if (input.read() != -1) {
            throw new IOException("TileEntity NBT has trailing bytes");
        }
        return canonical(nbt, codecs);
    }

    /**
     * 采集期的插件落点：按实体 id 找贡献者做字段级处理。
     *
     * <p>包内可见以便同包用例直接压这条不变量（需要一个世界对象才能走 {@code capture} 全路径，
     * 而这里才是关键语义所在）。</p>
     *
     * <p><b>实体 id 不变是硬约束</b>：payload 的 id 决定"这份数据是谁写的"，也是读入端选择贡献者的
     * 键。插件改动 id 会让 payload 声称自己是另一种实体（读入端据此建出错误的实体类型），因此这里
     * 直接拒绝——跨版本改名属于读入侧（{@link TileEntityCodec#onApply}）。</p>
     *
     * <p><b>失败范围</b>：这里抛异常 = <b>整份捕获失败</b>（调用方记为 {@code CAPTURE_FAILED}），
     * 不是"跳过这一格"。</p>
     *
     * @param nbt 已剥离坐标的实体 NBT
     * @return 处理后的同一实体 NBT；无贡献者时原样返回
     * @throws IOException 无实体 id、贡献者返回 null 或改了实体 id
     */
    static NBTTagCompound applyCaptureCodec(NBTTagCompound nbt) throws IOException {
        return applyCaptureCodec(nbt, TileEntityCodecs::lookup);
    }

    private static NBTTagCompound applyCaptureCodec(NBTTagCompound nbt,
        java.util.function.Function<String, TileEntityCodec> codecs) throws IOException {
        String entityId = nbt.getString("id");
        if (entityId.isEmpty()) {
            throw new MalformedBlueprintException(
                "TileEntity NBT has no entity id; cannot tell which codec contributes to it");
        }
        TileEntityCodec codec = codecs.apply(entityId);
        if (codec == null) {
            return nbt;
        }
        NBTTagCompound processed = codec.onCapture(nbt);
        if (processed == null) {
            throw new IOException("TileEntity codec " + codec.id() + " returned null from onCapture: " + entityId);
        }
        if (!entityId.equals(processed.getString("id"))) {
            throw new IOException("TileEntity codec " + codec.id() + " changed the entity id from " + entityId
                + " to " + processed.getString("id") + "; entity identity must be preserved on capture");
        }
        return processed;
    }

    /**
     * 实体的<b>规范形态</b>：按实体 id 找贡献者做读入期处理，无贡献者时原样返回（= 原版行为）。
     *
     * <p>读入路径（{@code validate} / {@code apply} / {@code matches} 的 payload 侧）统一经过这里，
     * 因此"校验放行"与"恢复写入"看到的是同一形态。包内可见以便同包用例直接断言。</p>
     *
     * <p><b>失败范围</b>：这里抛异常 = <b>该格放置失败</b>（整次作业失败并回滚已写入部分），
     * 不是"跳过该槽"。状态码分两支：抛 {@link MalformedBlueprintException}（缺实体 id）时按 cause
     * 链认成 {@code MALFORMED_BLUEPRINT(8)}；贡献者返回 null 抛的是普通 {@code IOException}，
     * 会落到 {@code PLACEMENT_FAILED}。</p>
     *
     * @param nbt 已过限额与结构校验的实体 NBT
     * @return 处理后的实体 NBT
     * @throws IOException 无实体 id，或贡献者返回 null
     */
    static NBTTagCompound canonical(NBTTagCompound nbt) throws IOException {
        return canonical(nbt, TileEntityCodecs::lookup);
    }

    private static NBTTagCompound canonical(NBTTagCompound nbt,
        java.util.function.Function<String, TileEntityCodec> codecs) throws IOException {
        if (nbt == null) {
            throw new MalformedBlueprintException("TileEntity NBT root tag is missing");
        }
        String entityId = nbt.getString("id");
        if (entityId.isEmpty()) {
            throw new MalformedBlueprintException("TileEntity NBT has no entity id");
        }
        TileEntityCodec codec = codecs.apply(entityId);
        if (codec == null) {
            return nbt;
        }
        NBTTagCompound processed = codec.onApply(nbt);
        if (processed == null) {
            throw new IOException("TileEntity codec " + codec.id() + " returned null from onApply: " + entityId);
        }
        return processed;
    }

    /**
     * 读入侧的字节判据：只按解码上限（{@code maxDecompressedTileEntityPayloadBytes}）判。
     *
     * <p>wire / 存储上限由 {@code QzbpBinaryCodec} 在读回时判，这里不必也不该重复——报错要点名到底是谁
     * 挡下的，否则运维会去调错键。<b>两个判据都按"来源"报</b>：字节上限的来源由 {@code bytesBinding} 给出
     * （运行态解码键 / 实例固定值 / 调用方传参），深度上限由 {@code depthBinding} 给出——此前的实现把键名
     * 硬编码进消息，于是固定实例与显式重载会报出一个与本次判定无关的键（独立审查实测：固定 {@code (16,4096)}
     * 时消息称"解码上限 4096 是 maxDecompressedTileEntityPayloadBytes"，而该键当时是 4194304）。</p>
     *
     * @param payload             待判定载荷
     * @param maxNbtDepth         本次生效的嵌套深度上限
     * @param maxDecompressedBytes 本次生效的字节上限
     * @param depthBinding        深度上限的来源描述（进报错文案）
     * @param bytesBinding        字节上限的来源描述（进报错文案）
     * @throws MalformedBlueprintException 字节或深度超限
     */
    static void requireWithinDecodeLimit(byte[] payload, int maxNbtDepth, int maxDecompressedBytes,
        String depthBinding, String bytesBinding) throws MalformedBlueprintException {
        if (payload.length > maxDecompressedBytes) {
            throw new MalformedBlueprintException(
                "TileEntity NBT payload is " + payload.length + " bytes and exceeds the decode limit of "
                    + maxDecompressedBytes + " (bound by " + bytesBinding + ")"
                    + "; raise the limit or shrink the blueprint");
        }
        NbtDepthScanner.requireDepth(payload, maxNbtDepth, depthBinding);
    }

    /**
     * 写出侧的字节判据：按 {@link #storageByteBudget} 得到的预算判，报错点名<b>真正绑住本次判定的那个上限</b>。
     *
     * <p><b>为什么与读入侧分成两条</b>：两个方向的字节预算不是同一个数——读入只受解码上限约束，写出还要
     * 受<b>运行态</b> wire / 存储上限约束。此前两处共用一条判据、消息里恒写"两个键取较小者"，读入侧报出的
     * "较小者"其实是它没读过的那个键（独立审查实测：wire=1048576 时，读入侧消息说 4194304 是两个键的
     * 较小者）。分成两条后口径与实现一致：<b>写出取较小者、读入只按解码上限</b>，消息各自点名。</p>
     *
     * <p><b>点名的是"来源"而不是"min"</b>：固定限额实例的解码上限来自构造器，"min of 两个配置键"对它
     * 是假话（审查实测：实例上限 2048 时消息曾称 2048 是两键的 min，而两键 min 实为 1048576）。
     * 因此这里直接报 {@code bindingLimit}——写出侧预算被谁绑住就报谁，运维照名字调。</p>
     *
     * @param payload       待判定载荷
     * @param maxNbtDepth   本次生效的嵌套深度上限
     * @param budget        本次判定的字节预算（由 {@link #storageByteBudget} 算出）
     * @param bindingLimit  该预算的来源描述（同一处算出），直接进报错文案
     * @param depthBinding  深度上限的来源描述（同样由来源对象给出），深度超限时进报错文案
     * @throws MalformedBlueprintException 字节或深度超限
     */
    static void requireWithinStorageBudget(byte[] payload, int maxNbtDepth, int budget, String bindingLimit,
        String depthBinding) throws MalformedBlueprintException {
        if (payload.length > budget) {
            throw new MalformedBlueprintException(
                "TileEntity NBT payload is " + payload.length + " bytes and exceeds the payload byte limit of "
                    + budget + " (bound by " + bindingLimit + ")"
                    + "; raise the limit or shrink the blueprint");
        }
        NbtDepthScanner.requireDepth(payload, maxNbtDepth, depthBinding);
    }

    private static void removeCoordinates(NBTTagCompound nbt) {
        nbt.removeTag("x");
        nbt.removeTag("y");
        nbt.removeTag("z");
    }
}
