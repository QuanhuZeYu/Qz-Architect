package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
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
     * 两种语言的键都必须真实存在、且文案非空。
     *
     * <p>键名与 lang 的一致性此前只靠人工核对（与 {@code PlacementOpenFailureTest} 的同形守卫同一条理由）；
     * 读数行也一并纳入——控制台与 HUD 直接取这几句，缺一句就是界面上少一行。</p>
     */
    @Test
    public void everyRunStatusKeyExistsInBothLanguageFiles() throws IOException {
        Set<String> required = new HashSet<String>();
        for (RunPhase phase : RunPhase.values()) {
            required.add(PlacementStatusKeys.runPhaseKey(phase));
        }
        for (RunWait wait : RunWait.values()) {
            required.add(PlacementStatusKeys.runWaitKey(wait));
        }
        required.add("qz_architect.placement.run.line.none");
        required.add("qz_architect.placement.run.line.active");
        required.add("qz_architect.placement.run.line.terminal");
        for (String locale : new String[] { "zh_CN", "en_US" }) {
            Map<String, String> entries = readLang(locale);
            for (String key : required) {
                String value = entries.get(key);
                assertTrue(locale + " 缺少键 " + key, value != null);
                assertTrue(locale + " 的 " + key + " 文案为空", value.trim().length() > 0);
            }
        }
    }

    /**
     * 逐行解析 {@code key=value}。
     *
     * <p><b>为什么必须真的解析</b>：用 {@code content.contains(key + "=")} 时，注释里的一句、或另一个键
     * 的后缀含相同文本，都能让它通过——那样的"守卫"只证明文件里有这串字符，证明不了语言加载器读得到
     * 这条键，也证明不了文案非空。</p>
     */
    private static Map<String, String> readLang(String locale) throws IOException {
        Path file = Paths.get(LANG_DIR + locale + ".lang");
        assertTrue("缺少语言文件: " + file.toAbsolutePath(), Files.isRegularFile(file));
        Map<String, String> entries = new HashMap<String, String>();
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            entries.put(line.substring(0, separator), line.substring(separator + 1));
        }
        return entries;
    }
}
