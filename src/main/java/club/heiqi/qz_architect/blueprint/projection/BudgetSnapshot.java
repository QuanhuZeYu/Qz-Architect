package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 材料清单的预算元信息；正文仍由 {@link MaterialManifest} 持有。
 *
 * <p>identity 是预算生产者生成的稳定内容身份，须覆盖完整 QZBP、变换、全域口径版本、策略与解释环境。
 * 纯平移和层序不参与材料量身份。此类型只校验完整性，不负责计算或信任身份；首次使用时由生产者验证。
 * 前缀按规范扫描顺序计格，VALID 必须覆盖全体；空材料表仍可对应合法完整预算。</p>
 */
public final class BudgetSnapshot {

    public static final BudgetSnapshot UNKNOWN = new BudgetSnapshot(BudgetStatus.UNKNOWN, 0L, "", 0L, 0L);

    private final BudgetStatus status;
    private final long generation;
    private final String identity;
    private final long scannedPrefix;
    private final long expectedVolume;

    public BudgetSnapshot(BudgetStatus status, long generation, String identity, long scannedPrefix, long expectedVolume) {
        this.status = Objects.requireNonNull(status, "status");
        this.identity = Objects.requireNonNull(identity, "identity");
        if (generation < 0L || scannedPrefix < 0L || expectedVolume < 0L || scannedPrefix > expectedVolume) {
            throw new IllegalArgumentException("Invalid budget generation or scanned prefix");
        }
        if (status == BudgetStatus.UNKNOWN) {
            if (generation != 0L || !identity.isEmpty() || scannedPrefix != 0L || expectedVolume != 0L) {
                throw new IllegalArgumentException("Unknown budget must have empty metadata");
            }
        } else {
            // 蓝图解析失败可能尚无体积；只有 FAILED 可表达 0/0，不能把未知体积伪装成完整预算。
            if (generation == 0L || identity.isEmpty()
                || (expectedVolume == 0L && status != BudgetStatus.FAILED)) {
                throw new IllegalArgumentException("Known budget requires generation, identity and a valid volume");
            }
            if (status == BudgetStatus.VALID && scannedPrefix != expectedVolume) {
                throw new IllegalArgumentException("Valid budget must cover the entire blueprint");
            }
            if (status == BudgetStatus.PARTIAL && scannedPrefix == expectedVolume) {
                throw new IllegalArgumentException("Partial budget must have an unfinished prefix");
            }
        }
        this.generation = generation;
        this.scannedPrefix = scannedPrefix;
        this.expectedVolume = expectedVolume;
    }

    public BudgetStatus getStatus() {
        return status;
    }

    public long getGeneration() {
        return generation;
    }

    public String getIdentity() {
        return identity;
    }

    public long getScannedPrefix() {
        return scannedPrefix;
    }

    public long getExpectedVolume() {
        return expectedVolume;
    }
}
