package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.PlacementJob.Stage;

/**
 * <b>放置阶段码是跨端契约</b>：它随 {@code Progress} 与 {@code ResultDetail.STAGE} 以字节发给客户端，
 * 客户端再用 {@link PlacementStatusKeys#stageKey(int)} 换成语言键。
 *
 * <p>为什么必须有这条用例：这些值此前来自 {@code Stage.ordinal()}——在枚举中间插一个阶段就会静默改变
 * 所有跨端取值（服务端照发、客户端把「写入阶段」显示成「回滚阶段」）。改成显式码之后，本用例把码表钉住，
 * 并核对客户端对每个码都有文案键；改动协议就必须在这里显式改，而不是被声明顺序悄悄带走。</p>
 *
 * <p><b>边界</b>：本条只核对「码 ↔ 名 ↔ 客户端键」三者一致，不覆盖网络编解码本身（那条由协议测试覆盖）；
 * 客户端语言文件是否真的存在对应键也不在本条覆盖范围内。</p>
 */
public class PlacementStageWireCodeTest {

    /** 线上码表（与 4.x 起客户端已发布的取值逐一相同）。改这张表 ＝ 改协议。 */
    @Test
    public void wireCodeTableIsStable() {
        Map<String, Integer> expected = new LinkedHashMap<String, Integer>();
        expected.put("PREFLIGHT", 0);
        expected.put("SNAPSHOT", 1);
        expected.put("APPLY", 2);
        expected.put("FINALIZE", 3);
        expected.put("VERIFY", 4);
        expected.put("NOTIFY", 5);
        expected.put("ROLLBACK", 6);
        expected.put("ROLLBACK_FINALIZE", 7);
        expected.put("ROLLBACK_VERIFY", 8);
        expected.put("ROLLBACK_NOTIFY", 9);
        expected.put("DONE", 10);

        Map<String, Integer> actual = new LinkedHashMap<String, Integer>();
        for (Stage stage : Stage.values()) {
            actual.put(stage.name(), Integer.valueOf(stage.wireCode()));
        }

        assertEquals("阶段码表就是跨端契约：改它等于改协议，必须同步客户端语言键", expected, actual);
    }

    /**
     * 每个阶段码都必须在客户端映射到<b>它自己</b>的文案键。
     *
     * <p>只断言「不是 .unknown」是不够的：一个恒返回 preflight 键的实现照样通过，而那正是本表要防的
     * 「服务端发写入、客户端显示预检」——独立审查实测该常量实现能让全仓全绿。</p>
     */
    @Test
    public void everyWireCodeMapsToItsOwnClientKey() {
        String[][] expected = {
            { "PREFLIGHT", "qz_architect.placement.stage.preflight" },
            { "SNAPSHOT", "qz_architect.placement.stage.snapshot" },
            { "APPLY", "qz_architect.placement.stage.apply" },
            { "FINALIZE", "qz_architect.placement.stage.finalize" },
            { "VERIFY", "qz_architect.placement.stage.verify" },
            { "NOTIFY", "qz_architect.placement.stage.notify" },
            { "ROLLBACK", "qz_architect.placement.stage.rollback" },
            { "ROLLBACK_FINALIZE", "qz_architect.placement.stage.rollback_finalize" },
            { "ROLLBACK_VERIFY", "qz_architect.placement.stage.rollback_verify" },
            { "ROLLBACK_NOTIFY", "qz_architect.placement.stage.rollback_notify" },
            { "DONE", "qz_architect.placement.stage.done" },
        };
        assertEquals("阶段数必须与表一致", expected.length, Stage.values().length);
        for (String[] pair : expected) {
            Stage stage = Stage.valueOf(pair[0]);
            assertEquals(stage + " 的客户端文案键", pair[1], PlacementStatusKeys.stageKey(stage.wireCode()));
        }
    }
}
