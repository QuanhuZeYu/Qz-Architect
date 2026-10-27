package club.heiqi.qz_architect.core.material;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 整份蓝图的材料总需求；不读取世界，不扣库存，不表达建造进度。 */
public final class MaterialDemand {
    public static final int MAX_ROWS = 64;
    public static final int MAX_IDENTITY_LENGTH = 4096;
    private MaterialDemand() {}

    /** 精确注册物品身份和 damage；需要额外物品数据才能确定的材料必须保持未解算。 */
    public static final class Row {
        public final String identity;
        public final int damage;
        public final long count;
        public Row(String identity, int damage, long count) {
            this.identity = Objects.requireNonNull(identity);
            if (!identity.contains(":") || identity.length() > MAX_IDENTITY_LENGTH || damage < 0 || count <= 0)
                throw new IllegalArgumentException("材料身份、damage 或数量无效");
            this.damage = damage;
            this.count = count;
        }
    }

    /** identity 字典序、damage 升序。unresolved 是全内容未解算单元数，不随 query 改变。
     * 单格主体按实际格位计数，组合按实际语义组计一次，实体和附加记录各自独立。
     * query 按注册 identity 不区分大小写包含筛选；空游标为首页，nextCursor 为 null 表示结束。
     * 游标只对同一内容、材料注册版本及 query 的缓存快照有效；失效通过 Outcome.failed 报告。 */
    public static final class Page {
        public final List<Row> rows;
        public final boolean more;
        public final String nextCursor;
        public final long unresolved;
        public Page(List<Row> rows, boolean more, String nextCursor, long unresolved) {
            if (rows.size() > MAX_ROWS || unresolved < 0 || more != (nextCursor != null && !nextCursor.isEmpty()))
                throw new IllegalArgumentException("材料分页状态无效");
            ArrayList<Row> copy = new ArrayList<>(rows);
            for (Row row : copy) Objects.requireNonNull(row);
            this.rows = Collections.unmodifiableList(copy);
            this.more = more;
            this.nextCursor = nextCursor;
            this.unresolved = unresolved;
        }
    }
}
