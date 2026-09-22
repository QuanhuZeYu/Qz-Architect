package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Objects;

/**
 * 冻结配置和能力的成对结果；能力不得借旧快照读取当前全局解释规则。
 * 只持有不可变规则数据，不拥有文件或世界租约；在途作业持有快照即可保留旧解释直至责任收敛。
 */
public final class BoundContribution<T> {
    private final ContributionDescriptor<T> descriptor;
    private final T implementation;

    public BoundContribution(ContributionDescriptor<T> descriptor, T implementation) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.implementation = descriptor.capability().type().cast(Objects.requireNonNull(implementation, "implementation"));
    }

    public ContributionDescriptor<T> descriptor() { return descriptor; }
    public T implementation() { return implementation; }
}
