package club.heiqi.qz_architect.blueprint.execution;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.job.JobId;

/** 完成回执的关联值；来源及规则水位为完整签名，不是宿主对象句柄。 */
public final class StageIdentity {
    private final JobId job;
    private final long generation, work, attempt;
    private final String source, rules;
    StageIdentity(JobId job, long generation, long work, long attempt, String source, String rules) {
        this.job = Objects.requireNonNull(job, "job");
        this.generation = generation; this.work = work; this.attempt = attempt;
        this.source = Objects.requireNonNull(source, "source");
        this.rules = Objects.requireNonNull(rules, "rules");
    }
    public JobId job() { return job; }
    public long generation() { return generation; }
    public long work() { return work; }
    public long attempt() { return attempt; }
    public String source() { return source; }
    public String rules() { return rules; }
}
