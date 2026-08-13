package club.heiqi.qz_architect.blueprint.ghost;

/** 追加一个精确模型，或明确拒绝未支持状态的平台适配器。 */
public interface GhostModelResolver {

    boolean append(GhostModelContext context, GhostMesh.Builder output);
}
