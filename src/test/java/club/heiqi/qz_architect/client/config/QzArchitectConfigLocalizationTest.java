package club.heiqi.qz_architect.client.config;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/**
 * 客户端偏好配置页的语言键覆盖（第 67 路 R67-O10）。
 *
 * <p>第 66 路 I4 实测：批次 130 新增的 3 个键在 zh_CN / en_US 里全缺 label 与 tooltip，配置页会显示键名 +
 * 兜底 helper——而 {@link QzArchitectConfigLocalization} 的类注释自述「新增键时只需同步两个语言文件」。
 * 本类把「每个键 × label/tooltip × 两种语言都必须有非空文案」钉成可执行判据：将来新增键漏改语言文件
 * 会当场变红。</p>
 */
public class QzArchitectConfigLocalizationTest {

    @Test
    public void everyClientKeyHasLabelAndTooltipInBothLanguages() throws Exception {
        Map<String, String> chinese = load("zh_CN");
        Map<String, String> english = load("en_US");
        int checked = 0;
        for (String path : QzArchitectClientConfigSchema.paths()) {
            for (String key : new String[] {
                QzArchitectConfigLocalization.labelKey(path),
                QzArchitectConfigLocalization.tooltipKey(path) }) {
                assertTrue("zh_CN 缺语言键 " + key, chinese.containsKey(key));
                assertTrue("en_US 缺语言键 " + key, english.containsKey(key));
                assertFalse("zh_CN 的 " + key + " 不得为空", chinese.get(key).trim().isEmpty());
                assertFalse("en_US 的 " + key + " 不得为空", english.get(key).trim().isEmpty());
                checked++;
            }
        }
        assertTrue("必须至少覆盖一个键", checked > 0);
    }

    private static Map<String, String> load(String locale) throws IOException {
        String resource = "/assets/qz_architect/lang/" + locale + ".lang";
        InputStream stream = QzArchitectConfigLocalizationTest.class.getResourceAsStream(resource);
        assertNotNull("语言资源缺失：" + resource, stream);
        Map<String, String> entries = new HashMap<String, String>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                int split = line.indexOf('=');
                if (split > 0) {
                    entries.put(line.substring(0, split).trim(), line.substring(split + 1));
                }
            }
        } finally {
            reader.close();
        }
        return entries;
    }
}
