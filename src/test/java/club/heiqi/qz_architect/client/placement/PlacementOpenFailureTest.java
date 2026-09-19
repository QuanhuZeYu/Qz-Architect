package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;

/**
 * 「可下载但当前不可放置」与「无效」必须分开报，且两个取值都得有落地文案。
 *
 * <p>这组断言替代的是一次实机点验：分类原本写在 {@code ClientBlueprintPlacementController} 的 catch
 * 分支里，而那条分支只有真实 GUI + 真实档案目录才走得到（第 75 路审查实测：删掉该分支、或把键换成
 * 无效键，613 例全绿）。分类抽成枚举之后，三件事都能在纯 JVM 下遍历验证。</p>
 */
public class PlacementOpenFailureTest {

    private static final String LANG_DIR = "src/main/resources/assets/qz_architect/lang/";

    @Test
    public void everyValueCarriesItsOwnTranslationKey() {
        Set<String> keys = new HashSet<String>();
        for (PlacementOpenFailure value : PlacementOpenFailure.values()) {
            assertTrue("分类必须有语言键: " + value, value.translationKey().startsWith("qz_architect.placement."));
            assertTrue("语言键不得重复: " + value.translationKey(), keys.add(value.translationKey()));
        }
        assertEquals(PlacementOpenFailure.values().length, keys.size());
    }

    /**
     * 两个键都必须在两种语言里真实存在——键名与 lang 的一致性此前只靠人工核对
     * （第 75 路审查 O6：改错键不会有任何用例变红）。
     */
    @Test
    public void everyTranslationKeyExistsInBothLanguageFiles() throws IOException {
        for (String locale : new String[] { "zh_CN", "en_US" }) {
            Path file = Paths.get(LANG_DIR + locale + ".lang");
            assertTrue("缺少语言文件: " + file.toAbsolutePath(), Files.isRegularFile(file));
            String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            for (PlacementOpenFailure value : PlacementOpenFailure.values()) {
                assertTrue(locale + " 缺少 " + value.translationKey(),
                    content.contains(value.translationKey() + "="));
            }
        }
    }

    @Test
    public void budgetExceededIsRecognisedByItsDedicatedExceptionType() {
        // 十项 decode policy 限额共用这一个专用抛出类型：它必须与普通格式问题分开，
        // 否则玩家会去怀疑文件坏了，而不是去调限额。
        assertSame(PlacementOpenFailure.BUDGET_EXCEEDED, PlacementOpenFailure.of(
            new BlueprintTooLargeException("String byte length exceeds decode policy")));
        assertSame(PlacementOpenFailure.INVALID,
            PlacementOpenFailure.of(new BlueprintFormatException("Invalid QZBP magic")));
        assertSame(PlacementOpenFailure.INVALID,
            PlacementOpenFailure.of(new IOException("Blueprint file is empty")));
        assertSame(PlacementOpenFailure.INVALID,
            PlacementOpenFailure.of(new IllegalStateException("Blueprint file changed while it was being read")));
    }

    @Test
    public void onlyBudgetExceededIsLoggedAsAnOperationalWarning() {
        assertTrue(PlacementOpenFailure.BUDGET_EXCEEDED.isBudgetExceeded());
        assertFalse(PlacementOpenFailure.INVALID.isBudgetExceeded());
    }
}
