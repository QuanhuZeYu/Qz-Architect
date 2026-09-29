package club.heiqi.qz_architect.blueprint.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 一次瞬时核对的结果：只描述观察这一刻，不承诺世界之后不变。 */
public final class VerificationResult {
    private final int matchedCount;
    private final List<Long> mismatchedIndices;

    VerificationResult(int matchedCount, List<Long> mismatchedIndices) {
        if (matchedCount < 0) throw new IllegalArgumentException("Matched count must not be negative");
        this.matchedCount = matchedCount;
        this.mismatchedIndices = Collections.unmodifiableList(new ArrayList<Long>(mismatchedIndices));
    }

    public boolean isClean() { return mismatchedIndices.isEmpty(); }
    public int matchedCount() { return matchedCount; }
    /** 与目标不一致的成员索引，按计划动作顺序排列。 */
    public List<Long> mismatchedIndices() { return mismatchedIndices; }

    @Override
    public String toString() {
        return "VerificationResult{matched=" + matchedCount + " mismatched=" + mismatchedIndices + "}";
    }
}
