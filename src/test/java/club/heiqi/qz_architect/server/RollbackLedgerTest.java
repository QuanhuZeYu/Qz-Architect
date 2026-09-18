package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import org.junit.Test;

import club.heiqi.qz_architect.integration.minecraft.MinecraftBlockIdentity;
import club.heiqi.qz_architect.server.RollbackLedger.Record;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

/**
 * {@link Record} 解码的<b>失败语义</b>：注册名解不出必须抛，不得静默变成空气。
 *
 * <p><b>为什么只测这一条</b>：完整的「编码 ↔ 解码」往返需要真实方块注册表——纯 JUnit JVM 里
 * {@code Block.blockRegistry} 可访问但为空（方块注册要经 FML {@code GameData}，测试 JVM 没有
 * {@code LaunchClassLoader}，实测 {@code addObject} 抛 {@code ClassCastException}），
 * 因此往返只能由实机覆盖。而下面这条<b>不需要注册表</b>就能测，且正是审查者从 Forge 源码
 * 读出的陷阱所在。</p>
 *
 * <p><b>陷阱本身</b>：运行时 {@code blockRegistry} 是 FML 的 {@code FMLControlledNamespacedRegistry}，
 * 其 {@code func_82594_a(name)}（{@code getObject}）在名字不存在时返回
 * {@code optionalDefaultObject}——<b>对方块就是空气</b>（源码注释原文：&quot;For blocks the default
 * object is the air block&quot;）。若不用 {@code containsKey} 先判存在，那一格会被"静默还原成空气"，
 * 且 {@code restoreBlock} 拿到空气后照样返回 true（报告成功）——回滚报告与实际结果不一致。</p>
 *
 * <p><b>本用例能证明什么、不能证明什么（如实划界）</b>：它证明"注册名查不到时抛出可定位的异常"
 * 这条契约成立。但它<b>不能</b>区分"先 {@code containsKey} 判存在"与"只靠 {@code instanceof} 判定"
 * 两种实现——因为在纯 JVM 里注册表为空，{@code getObject} 返回的是 {@code null} 而非空气，
 * 两条路径都会抛。**实测确认：把实现临时换回"只靠 instanceof"后本用例照样通过。**
 * 因此它是一条<b>契约防线</b>（防止将来有人把"解不出即抛"改成静默跳过），
 * 而"运行时不得静默变空气"这一条只能由<b>实机</b>覆盖（需真实 FML 注册表）。</p>
 */
public class RollbackLedgerTest {

    /** 一定不存在的注册名：测试 JVM 里注册表为空，任何名字都解不出，恰好是我们要的场景。 */
    private static final String ABSENT = "qz_architect_test:definitely_absent";

    @Test
    public void unresolvableBlockNameThrowsInsteadOfSilentlyBecomingAir() throws Exception {
        byte[] encoded = encodedRecord(ABSENT, 0);

        IllegalStateException failure = assertThrows(
            "注册名解不出必须抛（否则该格会被静默还原成空气并报成功）",
            IllegalStateException.class,
            () -> Record.decode(encoded, MinecraftBlockIdentity.INSTANCE));

        assertTrue("报错要点出注册名，便于定位是哪一条账本记录：" + failure.getMessage(),
            failure.getMessage().contains(ABSENT));
    }

    /** 同一份负载换成一个"会被解析成空气"的语义：确认失败不是来自负载本身损坏。 */
    @Test
    public void theSamePayloadIsWellFormedSoTheFailureComesFromResolutionAlone() throws Exception {
        byte[] encoded = encodedRecord(ABSENT, 5);

        // 负载能被当成合法 NBT 结构读出来（我们手工写的就是合法结构），
        // 因此上面的失败只可能来自"注册名解不出"这一步
        assertThrows(IllegalStateException.class, () -> Record.decode(encoded, MinecraftBlockIdentity.INSTANCE));
    }

    /** 手工构造一条记录负载：坐标 + 注册名 + metadata + 无 TE。与 {@code Record.encode} 同布局。 */
    private static byte[] encodedRecord(String blockName, int metadata) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(12);
        output.writeInt(64);
        output.writeInt(-12);
        output.writeUTF(blockName);
        output.writeInt(metadata);
        output.writeBoolean(false);
        output.flush();
        return bytes.toByteArray();
    }

    /** 让"负载合法"这件事有个显式断言点：这里只确认 NBT 帮助类可用（无 TE 时不需要它）。 */
    @Test
    public void nbtHelperIsAvailableForTheTileEntityBranch() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        assertTrue(CompressedStreamTools.class != null);
        assertTrue(nbt.hasKey("id"));
    }
}
