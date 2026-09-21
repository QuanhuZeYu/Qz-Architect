package club.heiqi.qz_architect.blueprint.adapter;

/** 预算解释扩展的可验证语义签名；不依赖平台类型。 */
public interface BudgetSemanticContributor {

    /**
     * 返回跨进程稳定的规则/实现语义版本与全部有效配置签名。
     * id、类名、注册次数均不能单独充当语义证明；无法承诺时保留 null。
     * 规则或配置改变后，贡献者须调用所属门面的 invalidate()，使运行期缓存同步失效。
     * 未签名贡献仍能运行，但每次服务器会话中首次主动使用投影时必须重算预算。
     */
    default String budgetSemanticSignature() {
        return null;
    }
}
