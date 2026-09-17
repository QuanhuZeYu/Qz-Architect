package club.heiqi.qz_architect.blueprint.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 分组名校验测试：正向留能建出中文分组名的用例，负向逐条钉住「能作为目录名」的边界。
 *
 * <p>这套规则存在的理由就是两组反例：① 复用文件 stem 白名单会让中文分组名建不出来；② 不管文件名
 * 语义会让 {@code ..}、{@code a/b}、{@code CON} 这类名字进到目录名里。</p>
 */
public class BlueprintGroupNamesTest {

    @Test
    public void acceptsUserFacingNamesIncludingChinese() {
        assertEquals("城堡", BlueprintGroupNames.validate("  城堡 "));
        assertEquals("我的 房子", BlueprintGroupNames.validate("我的 房子"));
        assertEquals("Castle-2", BlueprintGroupNames.validate("Castle-2"));
        assertEquals("a.b", BlueprintGroupNames.validate("a.b"));
        assertTrue(BlueprintGroupNames.isValid("红石 机器"));
    }

    @Test
    public void rejectsPathSemanticsAndIllegalCharacters() {
        assertFalse(BlueprintGroupNames.isValid("."));
        assertFalse(BlueprintGroupNames.isValid(".."));
        assertFalse(BlueprintGroupNames.isValid("a/b"));
        assertFalse(BlueprintGroupNames.isValid("a\\b"));
        assertFalse(BlueprintGroupNames.isValid("a:b"));
        assertFalse(BlueprintGroupNames.isValid("a*b"));
        assertFalse(BlueprintGroupNames.isValid("a?b"));
        assertFalse(BlueprintGroupNames.isValid("a|b"));
        assertFalse(BlueprintGroupNames.isValid("a<b"));
        assertFalse(BlueprintGroupNames.isValid("a>b"));
        assertFalse(BlueprintGroupNames.isValid("a\"b"));
    }

    @Test
    public void rejectsWhitespaceEdgesAndTrailingDots() {
        // 带首尾空白一律非法：静默 trim 会让「我明明建了同名分组」无法解释。
        assertFalse(BlueprintGroupNames.isValid(" 城堡"));
        assertFalse(BlueprintGroupNames.isValid("城堡 "));
        assertFalse(BlueprintGroupNames.isValid("a."));
        assertFalse(BlueprintGroupNames.isValid("a "));
        assertThrows(IllegalArgumentException.class, () -> BlueprintGroupNames.validate("   "));
        assertThrows(IllegalArgumentException.class, () -> BlueprintGroupNames.validate(""));
        assertThrows(NullPointerException.class, () -> BlueprintGroupNames.validate(null));
    }

    @Test
    public void rejectsReservedDeviceNamesWithOrWithoutExtension() {
        assertFalse(BlueprintGroupNames.isValid("CON"));
        assertFalse(BlueprintGroupNames.isValid("con"));
        assertFalse(BlueprintGroupNames.isValid("NUL.txt"));
        assertFalse(BlueprintGroupNames.isValid("LPT9"));
        assertFalse(BlueprintGroupNames.isValid("com1.blueprints"));
        // 只是以保留名开头不算保留名。
        assertTrue(BlueprintGroupNames.isValid("CONSOLE"));
        assertTrue(BlueprintGroupNames.isValid("COM10"));
    }

    @Test
    public void rejectsControlCharactersAndOversizedNames() {
        assertFalse(BlueprintGroupNames.isValid("a\nb"));
        assertFalse(BlueprintGroupNames.isValid("a\u0000b"));
        StringBuilder oversized = new StringBuilder();
        for (int index = 0; index < 22; index++) {
            oversized.append('城');
        }
        assertEquals(66, BlueprintNameRules.utf8Bytes(oversized.toString()));
        assertFalse(BlueprintGroupNames.isValid(oversized.toString()));
        assertThrows(IllegalArgumentException.class, () -> BlueprintGroupNames.validate(oversized.toString()));
    }
}
