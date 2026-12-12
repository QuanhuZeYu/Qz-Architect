package club.heiqi.qz_architect.core.library;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Pattern;

/** 名称只影响显示和导出路径；不把路径反解为身份。 */
public final class BlueprintFileName {

    private static final Pattern RESERVED = Pattern.compile(
        "(?i)CON|PRN|AUX|NUL|CONIN[$]|CONOUT[$]|(?:COM|LPT)[0-9¹²³]");
    private static final String UNSAFE = "<>:\"/\\|?*";
    // 单个 UTF-16 码元至多占三个 UTF-8 字节，另留空间给消歧后缀和扩展名。
    private static final int STEM_LIMIT = 72;

    private BlueprintFileName() {}

    public static String preferred(String name) {
        StringBuilder stem = new StringBuilder();
        String trimmed = name.trim();
        int stemEnd = trimmed.length() - 4;
        if (stemEnd > 0 && trimmed.regionMatches(true, stemEnd, ".png", 0, 4)) trimmed = trimmed.substring(0, stemEnd);
        for (int offset = 0; offset < trimmed.length();) {
            int cp = trimmed.codePointAt(offset);
            int width = Character.charCount(cp);
            if (stem.length() + width > STEM_LIMIT) break;
            if (UNSAFE.indexOf(cp) >= 0 || Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE)
                stem.append('_');
            else stem.appendCodePoint(cp);
            offset += width;
        }
        while (stem.length() > 0) {
            char last = stem.charAt(stem.length() - 1);
            if (last != '.' && last != ' ') break;
            stem.setLength(stem.length() - 1);
        }
        if (stem.length() == 0) stem.append("蓝图");
        int dot = stem.indexOf(".");
        String device = stem.substring(0, dot < 0 ? stem.length() : dot).trim();
        if (RESERVED.matcher(device).matches()) stem.insert(0, '_');
        return stem.append(".png").toString();
    }

    /** 仅根据已发布的路径判断是否提供手动同步，不在 UI 线程做文件系统查询。 */
    public static boolean matches(String fileName, String name, UUID id) {
        String desired = preferred(name);
        if (fileName.equals(desired)) return true;
        String prefix = disambiguated(desired, id);
        if (!fileName.startsWith(prefix)) return false;
        String tail = fileName.substring(prefix.length());
        return tail.equals(".png") || tail.matches("-(?:[2-9]|[1-9][0-9])[.]png");
    }

    private static String disambiguated(String preferred, UUID id) {
        return preferred.substring(0, preferred.length() - 4) + " - " + id.toString().substring(0, 8);
    }

    /** 仅在同名时加稳定短标识；发布本身仍须禁止覆盖，不能依赖此处的存在性检查。 */
    static Path available(Path directory, String name, UUID id, Path current) throws FileAlreadyExistsException {
        String preferred = preferred(name);
        String alternate = disambiguated(preferred, id);
        for (int attempt = 0; attempt < 100; attempt++) {
            String tail = attempt < 2 ? "" : "-" + attempt;
            Path file = directory.resolve(attempt == 0 ? preferred : alternate + tail + ".png");
            if (file.equals(current) || Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return file;
        }
        throw new FileAlreadyExistsException(preferred, null, "重名文件过多，请换一个名称");
    }
}
