package club.heiqi.qz_architect.core.library;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 本地收藏和标签只属于完整卡内身份，不参与正文身份与实例版本。 */
public final class BlueprintMarks {

    public static final BlueprintMarks EMPTY = new BlueprintMarks(false, Collections.emptyList(), "");

    public final boolean favorite;
    public final List<String> tags;
    public final String problem;

    private BlueprintMarks(boolean favorite, List<String> tags, String problem) {
        this.favorite = favorite;
        this.tags = Collections.unmodifiableList(tags);
        this.problem = problem;
    }

    static BlueprintMarks unavailable(String problem) {
        return new BlueprintMarks(false, Collections.emptyList(), problem);
    }

    public static BlueprintMarks of(boolean favorite, String tags) {
        if (tags == null || tags.length() > 2048) throw new IllegalArgumentException("标签输入无效或过长");
        if (tags.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE
            || c == 0x2028 || c == 0x2029)) throw new IllegalArgumentException("标签不能包含控制字符、换行或无效字符");

        List<String> result = new ArrayList<>();
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String part : tags.replace('，', ',').split(",")) {
            int start = 0;
            int end = part.length();
            while (start < end && Character.isSpaceChar(part.charAt(start))) start++;
            while (end > start && Character.isSpaceChar(part.charAt(end - 1))) end--;
            String tag = part.substring(start, end);
            if (tag.isEmpty() || !seen.add(tag)) continue;
            if (tag.codePointCount(0, tag.length()) > 32) throw new IllegalArgumentException("每个标签最多 32 个字符");
            if (result.size() == 16) throw new IllegalArgumentException("每张蓝图最多 16 个标签");
            result.add(tag);
        }
        if (!favorite && result.isEmpty()) return EMPTY;
        return new BlueprintMarks(favorite, result, "");
    }

    public String text() {
        return String.join(", ", tags);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BlueprintMarks)) return false;
        BlueprintMarks marks = (BlueprintMarks) other;
        return favorite == marks.favorite && tags.equals(marks.tags) && problem.equals(marks.problem);
    }

    @Override
    public int hashCode() {
        return Objects.hash(favorite, tags, problem);
    }
}
