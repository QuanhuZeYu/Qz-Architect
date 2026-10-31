package club.heiqi.qz_architect.core.construction;

/** 施工资源或内部不变量失效；各单项边界直接向作业传播，由作业结束并排尾。 */
public final class ConstructionFailure extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public ConstructionFailure(String message) { super(message); }
    public ConstructionFailure(String message, Throwable cause) { super(message, cause); }
}
