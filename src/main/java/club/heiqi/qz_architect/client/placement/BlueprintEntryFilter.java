package club.heiqi.qz_architect.client.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/**
 * 档案列表的搜索与排序。
 *
 * <p>列表数据是文件系统快照（{@link BlueprintFileLoader#list()}），因此搜索与排序都是对内存快照的
 * 纯变换：过滤按 <b>文件名 / 显示名 / 分组名</b>不区分大小写匹配（分组名可搜，否则「按组找蓝图」就只能
 * 靠肉眼扫）；排序给出四档「最有用的顺序」——名称升序、
 * 尺寸 / 字节 / 时间降序。同一主键时以文件名升序、再以绝对路径升序兜底：列表行按**内容指纹**做
 * keyed 复用（见 {@code BlueprintBrowserScreen}），顺序不稳定会让界面看起来在跳。</p>
 */
public final class BlueprintEntryFilter {

    /** 排序档位：显示名（回退文件名）升序。 */
    public static final int SORT_NAME = 0;
    /** 排序档位：蓝图体积降序。 */
    public static final int SORT_SIZE = 1;
    /** 排序档位：文件字节数降序。 */
    public static final int SORT_BYTES = 2;
    /** 排序档位：最后修改时间降序。 */
    public static final int SORT_TIME = 3;
    /** 排序档位数量；界面档位表按 {@code 0..SORT_COUNT-1} 与之一一对应。 */
    public static final int SORT_COUNT = 4;

    private BlueprintEntryFilter() {}

    /**
     * 过滤 + 排序。
     *
     * @param entries  文件系统快照
     * @param query    关键词；null / 空白 = 不过滤
     * @param sortMode {@link #SORT_NAME} / {@link #SORT_SIZE} / {@link #SORT_BYTES} / {@link #SORT_TIME}
     * @return 不可变结果列表
     */
    public static List<BlueprintFileLoader.Entry> apply(
        List<BlueprintFileLoader.Entry> entries, String query, int sortMode) {
        Objects.requireNonNull(entries, "entries");
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<BlueprintFileLoader.Entry> result = new ArrayList<BlueprintFileLoader.Entry>(entries.size());
        for (BlueprintFileLoader.Entry entry : entries) {
            if (needle.isEmpty() || matches(entry, needle)) {
                result.add(entry);
            }
        }
        Collections.sort(result, comparator(sortMode));
        return Collections.unmodifiableList(result);
    }

    /**
     * @param entry            条目
     * @param lowerCaseNeedle  已 trim + 小写化的关键词（调用方保证非空）
     * @return 文件名、显示名或分组名是否包含关键词
     */
    static boolean matches(BlueprintFileLoader.Entry entry, String lowerCaseNeedle) {
        if (entry.getFileName().toLowerCase(Locale.ROOT).contains(lowerCaseNeedle)) {
            return true;
        }
        String group = entry.getGroup();
        if (group != null && group.toLowerCase(Locale.ROOT).contains(lowerCaseNeedle)) {
            return true;
        }
        BlueprintHeader header = entry.getHeader();
        String displayName = header == null ? null : header.getName();
        return displayName != null && displayName.toLowerCase(Locale.ROOT).contains(lowerCaseNeedle);
    }

    static Comparator<BlueprintFileLoader.Entry> comparator(int sortMode) {
        switch (sortMode) {
            case SORT_SIZE:
                return new Comparator<BlueprintFileLoader.Entry>() {

                    @Override
                    public int compare(BlueprintFileLoader.Entry first, BlueprintFileLoader.Entry second) {
                        int primary = Long.compare(volumeOf(second), volumeOf(first));
                        return primary != 0 ? primary : byFileName(first, second);
                    }
                };
            case SORT_BYTES:
                return new Comparator<BlueprintFileLoader.Entry>() {

                    @Override
                    public int compare(BlueprintFileLoader.Entry first, BlueprintFileLoader.Entry second) {
                        int primary = Long.compare(second.getByteLength(), first.getByteLength());
                        return primary != 0 ? primary : byFileName(first, second);
                    }
                };
            case SORT_TIME:
                return new Comparator<BlueprintFileLoader.Entry>() {

                    @Override
                    public int compare(BlueprintFileLoader.Entry first, BlueprintFileLoader.Entry second) {
                        int primary = Long.compare(second.getLastModifiedMillis(), first.getLastModifiedMillis());
                        return primary != 0 ? primary : byFileName(first, second);
                    }
                };
            case SORT_NAME:
            default:
                return new Comparator<BlueprintFileLoader.Entry>() {

                    @Override
                    public int compare(BlueprintFileLoader.Entry first, BlueprintFileLoader.Entry second) {
                        return byFileName(first, second);
                    }
                };
        }
    }

    /**
     * 显示名优先、回退文件名的升序比较（与列表显示的「名字」列同源）。
     *
     * <p>比较是 Unicode 码点序，不做本地化 collation：本地化排序要引入 {@code Collator} 与 Locale
     * 依赖（且结果随系统语言变化），而这里只需要一个<b>稳定且可预期</b>的顺序。</p>
     */
    private static int byFileName(BlueprintFileLoader.Entry first, BlueprintFileLoader.Entry second) {
        int compare = sortName(first).compareTo(sortName(second));
        if (compare != 0) {
            return compare;
        }
        // 兜底键必须落到绝对路径：一层分组之后「城堡/tower.qzbp」与「村庄/tower.qzbp」显示名与文件名
        // 都相同，只比文件名会返回 0，相对顺序就交给输入顺序——而列表行按内容指纹 keyed 复用，
        // 顺序不稳定会表现成行在跳。
        compare = first.getFileName().compareTo(second.getFileName());
        return compare != 0 ? compare : first.getPath().toString().compareTo(second.getPath().toString());
    }

    private static String sortName(BlueprintFileLoader.Entry entry) {
        BlueprintHeader header = entry.getHeader();
        String displayName = header == null ? null : header.getName();
        String name = displayName == null || displayName.isEmpty() ? entry.getFileName() : displayName;
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * 蓝图体积（格数）。
     *
     * <p>头部读取失败的条目按 0 处理（与界面「未知尺寸」一致），不把 null 当成空蓝图；
     * 体积用饱和乘法，避免放宽解码限额后 {@code sizeX*sizeY*sizeZ} 溢出 long 翻转排序。</p>
     */
    private static long volumeOf(BlueprintFileLoader.Entry entry) {
        BlueprintHeader header = entry.getHeader();
        if (header == null) {
            return 0L;
        }
        try {
            return Math.multiplyExact(
                Math.multiplyExact(header.getSizeX(), header.getSizeY()), header.getSizeZ());
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
