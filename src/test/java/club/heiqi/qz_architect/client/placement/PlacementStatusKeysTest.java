package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;

/**
 * 「每个状态域取值都有落地文案」的守卫。
 *
 * <p>{@link PlacementStatusKeys} 的类注释把这条写成了契约，但它此前只靠人工核对（键改名或拼错
 * 不会有任何用例变红）。运行相位与等待原因是运行观测新加的<b>状态域</b>枚举：它们不进回执码表，
 * 因此不会因为"没有产生点"被删，反过来也就没有别的用例会路过它们的键。</p>
 */
public class PlacementStatusKeysTest {

    private static final String LANG_DIR = "src/main/resources/assets/qz_architect/lang/";

    @Test
    public void everyRunPhaseCarriesItsOwnTranslationKey() {
        Set<String> keys = new HashSet<String>();
        for (RunPhase phase : RunPhase.values()) {
            String key = PlacementStatusKeys.runPhaseKey(phase);
            assertTrue("相位键必须落在放置命名域: " + key,
                key.startsWith("qz_architect.placement.run.phase."));
            assertTrue("相位键不得重复: " + key, keys.add(key));
        }
        assertEquals(RunPhase.values().length, keys.size());
    }

    @Test
    public void everyRunWaitCarriesItsOwnTranslationKey() {
        Set<String> keys = new HashSet<String>();
        for (RunWait wait : RunWait.values()) {
            String key = PlacementStatusKeys.runWaitKey(wait);
            assertTrue("等待键必须落在放置命名域: " + key,
                key.startsWith("qz_architect.placement.run.wait."));
            assertTrue("等待键不得重复: " + key, keys.add(key));
        }
        assertEquals(RunWait.values().length, keys.size());
    }

    /**
     * 两种语言的键都必须真实存在——键名与 lang 的一致性此前只靠人工核对
     * （与 {@code PlacementOpenFailureTest} 的同形守卫同一条理由）。
     */
    @Test
    public void everyRunStatusKeyExistsInBothLanguageFiles() throws IOException {
        Set<String> keys = new HashSet<String>();
        for (RunPhase phase : RunPhase.values()) {
            keys.add(PlacementStatusKeys.runPhaseKey(phase));
        }
        for (RunWait wait : RunWait.values()) {
            keys.add(PlacementStatusKeys.runWaitKey(wait));
        }
        for (String locale : new String[] { "zh_CN", "en_US" }) {
            Path file = Paths.get(LANG_DIR + locale + ".lang");
            assertTrue("缺少语言文件: " + file.toAbsolutePath(), Files.isRegularFile(file));
            String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            for (String key : keys) {
                assertTrue(locale + " 缺少 " + key, content.contains(key + "="));
            }
        }
    }
}
