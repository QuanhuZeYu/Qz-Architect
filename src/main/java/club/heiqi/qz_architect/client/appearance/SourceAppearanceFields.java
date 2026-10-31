package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;

import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.content.ForgeSourceFields;

/** 预览复用平台来源白名单读取，字节解释由共同内容边界维护。 */
final class SourceAppearanceFields {

    private SourceAppearanceFields() {}

    static SemanticValue read(byte[] input, String expected, String[] bytes, String[] ints, String[] floats)
        throws IOException {
        return ForgeSourceFields.read(input, expected, bytes, ints, floats);
    }

    static byte[] select(byte[] input, String[] names) throws IOException {
        return ForgeSourceFields.select(input, names);
    }
}
