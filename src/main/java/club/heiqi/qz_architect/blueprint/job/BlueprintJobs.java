package club.heiqi.qz_architect.blueprint.job;

/**
 * 提交能力面。submit 只接纳任务，不同步跑完整作业；接纳不保证未来成功。
 * 实例绑定宿主授权上下文，不相信请求自报的权限；调用者不能传入任意世界或玩家。
 * submit 在绑定 owner 上执行，只做有界校验、登记或排队，不阻塞等待后台结果。
 */
public interface BlueprintJobs {
    SubmissionResult submitCapture(CaptureRequest request);
    SubmissionResult submitPlacement(PlacementRequest request);
}
