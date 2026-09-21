package club.heiqi.qz_architect.blueprint.placement;

/**
 * 有限装配组的<b>纯数据描述</b>：一个格在目标局部坐标下相对其唯一伙伴的偏移，以及它是不是该组的规范锚点。
 *
 * <p><b>为什么只有两个成员</b>：门 / 双层植物 / 床都是<b>一对</b>方块（{@code groupSpanColumns &isin; {1, 2}}）；
 * 2B 只收这三种显式 kind（Q14：<b>不得</b>以 {@code compositePartnerOffset != null} 为收组判据——那会把
 * 必然整组失败的活塞也收进来），活塞支持留 2D。核心不知道 MC 类型：偏移与锚点判据都由平台侧折进
 * {@link PlacementGroupSource} 的实现。</p>
 *
 * <p><b>规范锚点</b>是成本所有者与写入顺序的第一个：下半 / 脚部（{@code metadata & 8 == 0}）那一半。
 * 组的价格只在锚点上收一次。</p>
 */
public final class AssemblyGroup {

    private static final AssemblyGroup NONE = new AssemblyGroup(null, false);

    private final int[] partnerOffset;
    private final boolean anchor;

    private AssemblyGroup(int[] partnerOffset, boolean anchor) {
        this.partnerOffset = partnerOffset;
        this.anchor = anchor;
    }

    /** @return 非组员 */
    public static AssemblyGroup none() {
        return NONE;
    }

    /**
     * @param partnerOffset 本格目标局部坐标下相对伙伴的偏移（长度 3）
     * @param anchor        本格是否是规范锚点（下半 / 脚部）
     */
    public static AssemblyGroup member(int[] partnerOffset, boolean anchor) {
        if (partnerOffset == null || partnerOffset.length != 3) {
            throw new IllegalArgumentException("Assembly group offset must have three components");
        }
        return new AssemblyGroup(partnerOffset.clone(), anchor);
    }

    /** @return 是否属于一个有限组 */
    public boolean isMember() {
        return partnerOffset != null;
    }

    /** @return 伙伴偏移的副本；非组员时抛错 */
    public int[] partnerOffset() {
        if (!isMember()) {
            throw new IllegalStateException("Not a finite assembly group member");
        }
        return partnerOffset.clone();
    }

    /** @return 是否是规范锚点（非组员时为 false） */
    public boolean isAnchor() {
        return anchor;
    }
}
