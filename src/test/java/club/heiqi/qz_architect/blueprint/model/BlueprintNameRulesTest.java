package club.heiqi.qz_architect.blueprint.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BlueprintNameRulesTest {

    private static String repeat(String unit, int count) {
        StringBuilder builder = new StringBuilder(unit.length() * count);
        for (int i = 0; i < count; i++) {
            builder.append(unit);
        }
        return builder.toString();
    }

    @Test
    public void defaultNameKeepsCapturePrefixAndDisplayTime() {
        assertEquals("Capture 2026-08-13 12:34:56 UTC", BlueprintNameRules.defaultName("2026-08-13 12:34:56 UTC"));
        assertThrows(NullPointerException.class, () -> BlueprintNameRules.defaultName(null));
    }

    @Test
    public void sanitizeTrimsLeadingAndTrailingWhitespaceOnly() {
        assertEquals("我的家", BlueprintNameRules.sanitize("  我的家  "));
        assertEquals("我的 家", BlueprintNameRules.sanitize(" 我的 家 "));
        assertEquals("", BlueprintNameRules.sanitize("   \t "));
        assertThrows(NullPointerException.class, () -> BlueprintNameRules.sanitize(null));
    }

    @Test
    public void validateReturnsTrimmedName() {
        assertEquals("车站", BlueprintNameRules.validate("  车站  "));
        assertEquals("Station A", BlueprintNameRules.validate("\tStation A\r\n"));
    }

    @Test
    public void emptyOrWhitespaceOnlyNamesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate(""));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("   "));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("\t\r\n "));
        // null 入参按 sanitize/defaultName 同一契约抛 NullPointerException；纯判定入口 isValid(null) 返回 false。
        assertThrows(NullPointerException.class, () -> BlueprintNameRules.validate(null));
        assertFalse(BlueprintNameRules.isValid(""));
        assertFalse(BlueprintNameRules.isValid("   "));
        assertFalse(BlueprintNameRules.isValid(null));
    }

    @Test
    public void controlCharactersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("a\u0000b"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("a\nb"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("a\tb"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("a\rb"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("a\u007Fb"));
        assertFalse(BlueprintNameRules.isValid("a\nb"));
    }

    @Test
    public void unpairedSurrogatesAreRejectedAsMalformedUnicode() {
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate("abc\uD800def"));
        assertFalse(BlueprintNameRules.isValid("abc\uD800def"));
    }

    @Test
    public void utf8ByteBoundaryIsEnforcedForChineseNames() {
        // 一个中文字符 UTF-8 编码 3 字节：21 字 = 63 字节（通过），22 字 = 66 字节（拒绝）。
        assertTrue(BlueprintNameRules.isValid(repeat("中", 21)));
        assertEquals(repeat("中", 21), BlueprintNameRules.validate(repeat("中", 21)));
        assertFalse(BlueprintNameRules.isValid(repeat("中", 22)));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate(repeat("中", 22)));
    }

    @Test
    public void utf8ByteBoundaryIsEnforcedForAsciiNames() {
        assertTrue(BlueprintNameRules.isValid(repeat("a", 64)));
        assertFalse(BlueprintNameRules.isValid(repeat("a", 65)));
        assertThrows(IllegalArgumentException.class, () -> BlueprintNameRules.validate(repeat("a", 65)));
    }

    @Test
    public void mixedWidthNamesCountBytesNotCharacters() {
        // "中" ×20 = 60 字节：+ "ab" = 62（通过），+ "abcd" = 64（恰好等于上限，通过），
        // + "abcde" = 65（越界，拒绝）。边界按 UTF-8 字节数而非字符数判定。
        assertTrue(BlueprintNameRules.isValid(repeat("中", 20) + "ab"));
        assertTrue(BlueprintNameRules.isValid(repeat("中", 20) + "abcd"));
        assertFalse(BlueprintNameRules.isValid(repeat("中", 20) + "abcde"));
    }

    @Test
    public void validChineseAndUnicodeNamesPassThrough() {
        assertEquals("城堡大厅", BlueprintNameRules.validate("城堡大厅"));
        assertEquals("测试 Test 01", BlueprintNameRules.validate("测试 Test 01"));
        assertTrue(BlueprintNameRules.isValid("基地\uD83D\uDE80"));
        assertEquals(BlueprintNameRules.MAX_UTF8_BYTES, 64);
    }
}
