package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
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
 * <p><b>模组知识走 {@link TileEntityCodecs} 扩展点，不变量留在本类</b>（用户裁定②）：某个实体 id
 * 的字段级处理（版本迁移、净化不该复制的字段、补 {@code writeToNBT} 漏掉的信息）只有模组自己知道，
 * 因此交给按实体 id 索引的插件；而<b>字节封装、限额（字节 + 嵌套深度）、尾随字节与实体 id 校验一律
 * 留在本类</b>——它们是对不可信输入的裁决，外包出去等于把数据安全防线交给插件（见
 * {@link TileEntityCodec} 的类注释）。无人接管时逐位等于原版行为（回归用例固定）。</p>
 *
 * <p><b>两个方向都判限额</b>：读入侧在把字节交给插件之前判（{@link #decodeWithin}），采集侧在把
 * payload 落成蓝图之前判（{@link #encodeForStorage}）——少了采集侧那一半，插件能造出<b>本端读不回</b>
 * 的档案（独立审查实测过：插件产出 6 MB payload 被原样接受，读回时超限）。</p>
 *
 * <p><b>规范形态</b>：读入路径为"限额 + 结构校验 → {@link #canonical}"，因此比较（{@code matches}）
 * 与恢复（{@code apply}）看到的是同一形态；<b>坐标始终由核心在解析之后写入</b>，插件改写不了目标格。
 * 但这条路径<b>不是唯一解 NBT 的地方</b>，同一份 payload 在三处口径不同：</p>
 * <ul>
 *   <li>{@link #transformSkull}（语义变换）：过限额，<b>不过</b>插件规范形态——变换只改朝向字段，
 *       不做 schema 迁移；</li>
 *   <li>{@code PlacementItemCostResolver.decodeTileEntity}（计价）：<b>两样都不过</b>，成立前提是
 *       放置作业同格先校验再计价（见该方法的注释）；</li>
 *   <li>本类的读入路径：两样都过。</li>
 * </ul>
 */
public final class MinecraftTileEntityDataAdapter {

    private final int fixedMaxNbtDepth;
    private final int fixedMaxDecompressedBytes;

    /** 每次调用实时读运行态的适配器（仓内生产路径默认用这个）。 */
    public MinecraftTileEntityDataAdapter() {
        this.fixedMaxNbtDepth = 0;
        this.fixedMaxDecompressedBytes = 0;
    }

    /**
     * 固定限额的适配器：本次实例的所有调用都用给定值。
     *
     * @param maxNbtDepth          NBT 嵌套深度上限（≥1）
     * @param maxDecompressedBytes 单条 TE payload 的字节上限（≥1）
     * @throws IllegalArgumentException 任一参数小于 1
     */
    public MinecraftTileEntityDataAdapter(int maxNbtDepth, int maxDecompressedBytes) {
        if (maxNbtDepth < 1) {
            throw new IllegalArgumentException("maxNbtDepth must be at least 1");
        }
        if (maxDecompressedBytes < 1) {
            throw new IllegalArgumentException("maxDecompressedBytes must be at least 1");
        }
        this.fixedMaxNbtDepth = maxNbtDepth;
        this.fixedMaxDecompressedBytes = maxDecompressedBytes;
    }

    public TileEntityData capture(World world, int x, int y, int z) throws IOException {
        Objects.requireNonNull(world, "world");
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            return null;
        }
        NBTTagCompound nbt = new NBTTagCompound();
        tileEntity.writeToNBT(nbt);
        removeCoordinates(nbt);
        return encodeForStorage(applyCaptureCodec(nbt));
    }

    /**
     * 采集期封装：编码后<b>按当下运行态限额裁决</b>，超限抛 {@link MalformedBlueprintException}。
     *
     * <p><b>为什么采集侧也要判</b>：限额是对"会被存储、会被另一端读回"的数据的裁决，不是只对读入
     * 的裁决。少了这一步，插件（或一个特别大的实体）能造出<b>本端读不回</b>的蓝图——用户拿到的
     * 是一份注定放不下的档案，而错误在采集时本可立刻报出（与受理期尺寸预检同一取向：不产出注定
     * 被拒的废件）。包内可见以便同包用例直接压这条不变量（走 {@code capture} 全路径需要世界对象）。</p>
     *
     * <p><b>已知代价（如实登记）</b>：本端限额可能<b>低于</b>目标端的限额（各自运行态配置），因此
     * 一次"本端拒、对端本可接受"的采集会被拦下。取舍是"宁可早报错，也不产出本端读不回的文件"；
     * 需要跨端放宽时，调大本端限额即可（配置真源在运行态，改完即生效）。</p>
     */
    static TileEntityData encodeForStorage(NBTTagCompound nbt) throws IOException {
        byte[] payload = encode(nbt);
        int[] limits = DecodeLimits.current();
        requireWithinBudget(payload, limits[0], limits[1]);
        return new TileEntityData(payload);
    }

    /**
     * 判定目标格<b>当前实体</b>是否已经是 payload 的规范形态。
     *
     * <p><b>两侧口径刻意不同</b>：payload 侧过 {@link #canonical}（插件读入期处理），世界侧取原样
     * {@code writeToNBT}。<b>不</b>把世界侧也过一遍插件的理由：规范形态的定义是"世界应该长成的样子"
     * ——{@code apply} 写入的就是规范形态，所以"世界 == canonical(payload)"才是正确判据；反过来把
     * 世界侧也规范化，会让"规范化后再规范化结果不同"的实现（非幂等迁移）判出假失败。</p>
     */
    public boolean matches(World world, int x, int y, int z, TileEntityData data) throws IOException {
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

    public void validate(TileEntityData data) throws IOException {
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
    public boolean apply(World world, int x, int y, int z, TileEntityData data) throws IOException {
        if (data == null) {
            if (world.getTileEntity(x, y, z) != null) {
                world.removeTileEntity(x, y, z);
            }
            return world.getTileEntity(x, y, z) == null;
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
        return matches(world, x, y, z, data);
    }

    /**
     * 头颅朝向的语义变换（唯一的原版 TE 特例，也是第三条 NBT 解码路径）。
     *
     * <p>本路径判限额（走 {@link #decodeWithin} 的字节 + 深度 + 尾随校验）但<b>不</b>做扩展点的
     * 规范形态：变换只改 {@code Rot} 字段，不承担 schema 迁移——迁移属于"读入世界"那一刻
     * （{@link #canonical}），不属于"改写蓝图坐标语义"。</p>
     */
    static TileEntityData transformSkull(
        TileEntityData data,
        Integer sourceRotation,
        Integer targetRotation) throws IOException {
        if (data == null) {
            throw new IOException("Skull transform requires TileEntity NBT");
        }
        // 静态入口没有实例字段可用，故显式取一次运行态值；与实例路径同源同语义
        int[] limits = DecodeLimits.current();
        NBTTagCompound nbt = decodeWithin(data, limits[0], limits[1]);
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
        return new TileEntityData(encode(nbt));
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
     * 一致"的调用方自己取一次并向下传（见 {@link #validate(TileEntityData, int, int)}）。</p>
     *
     * @return 长度为 2 的数组：{@code [maxNbtDepth, maxDecompressedBytes]}
     */
    private int[] effectiveLimits() {
        if (fixedMaxNbtDepth > 0 && fixedMaxDecompressedBytes > 0) {
            return new int[] { fixedMaxNbtDepth, fixedMaxDecompressedBytes };
        }
        return DecodeLimits.current();
    }

    private NBTTagCompound decode(TileEntityData data) throws IOException {
        int[] limits = effectiveLimits();
        return decodeWithin(data, limits[0], limits[1]);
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
    public void validate(TileEntityData data, int maxNbtDepth, int maxDecompressedBytes) throws IOException {
        if (data != null) {
            decodeWithin(data, maxNbtDepth, maxDecompressedBytes);
        }
    }

    /**
     * 受限解码：先把 payload 字节总量压入解压后字节上限（当前 QZBP wire 的 TE payload 为
     * 未压缩 NBT，上限即为 payload 长度；若未来 wire 引入压缩，此处在解压流上逐段计数），
     * 再做嵌套深度扫描，最后交给原版解析器。超限抛 {@link MalformedBlueprintException}。
     */
    private static NBTTagCompound decodeWithin(TileEntityData data, int maxNbtDepth, int maxDecompressedBytes)
        throws IOException {
        byte[] payload = data.getPayload();
        requireWithinBudget(payload, maxNbtDepth, maxDecompressedBytes);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        NBTTagCompound nbt = CompressedStreamTools.read(input);
        if (input.read() != -1) {
            throw new IOException("TileEntity NBT has trailing bytes");
        }
        return canonical(nbt);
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
        String entityId = nbt.getString("id");
        if (entityId.isEmpty()) {
            throw new MalformedBlueprintException(
                "TileEntity NBT has no entity id; cannot tell which codec contributes to it");
        }
        TileEntityCodec codec = TileEntityCodecs.lookup(entityId);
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
     * <p><b>失败范围</b>：这里抛异常 = <b>该格放置失败</b>；放置作业按 cause 链认成
     * {@code MALFORMED_BLUEPRINT(6)}（整次作业失败并回滚已写入部分），不是"跳过该槽"。</p>
     *
     * @param nbt 已过限额与结构校验的实体 NBT
     * @return 处理后的实体 NBT
     * @throws IOException 无实体 id，或贡献者返回 null
     */
    static NBTTagCompound canonical(NBTTagCompound nbt) throws IOException {
        if (nbt == null) {
            throw new MalformedBlueprintException("TileEntity NBT root tag is missing");
        }
        String entityId = nbt.getString("id");
        if (entityId.isEmpty()) {
            throw new MalformedBlueprintException("TileEntity NBT has no entity id");
        }
        TileEntityCodec codec = TileEntityCodecs.lookup(entityId);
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
     * 一份 payload 是否在给定预算内：先字节上限、再嵌套深度。<b>读入与采集共用同一条判据</b>
     *（两个方向口径必须一致，否则会出现"采得下、读不回"或反过来的自相矛盾）。
     */
    static void requireWithinBudget(byte[] payload, int maxNbtDepth, int maxDecompressedBytes)
        throws MalformedBlueprintException {
        if (payload.length > maxDecompressedBytes) {
            throw new MalformedBlueprintException(
                "TileEntity NBT payload is " + payload.length + " bytes and exceeds the decompressed limit of "
                    + maxDecompressedBytes + "; lower maxDecompressedTileEntityPayloadBytes or shrink the blueprint");
        }
        NbtDepthScanner.requireDepth(payload, maxNbtDepth);
    }

    private static void removeCoordinates(NBTTagCompound nbt) {
        nbt.removeTag("x");
        nbt.removeTag("y");
        nbt.removeTag("z");
    }
}
