package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.world.WorldServer;
import cpw.mods.fml.common.FMLCommonHandler;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.content.VanillaCaptureAdapter;
import club.heiqi.qz_architect.storage.binary.BodyWriter;

/** 服务端装配只依赖公共与平台类；开发入口关闭时不会触及客户端。 */
public final class ServerRuntime {
    public static final Logger LOG = LogManager.getLogger("QzArchitect");
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "qz-architect-content"); thread.setDaemon(false); return thread;
    });
    private final JobScheduler scheduler = new JobScheduler();
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> messages = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final ForgeJobDriver driver = new ForgeJobDriver(scheduler, () -> {
        Runnable result; while ((result = messages.poll()) != null) result.run();
    });
    private final Map<UUID, CaptureJob> jobs = new LinkedHashMap<>();
    private final Path temporary;
    private final BlueprintLibrary library;
    private final VanillaCaptureAdapter adapter = new VanillaCaptureAdapter();
    public ServerRuntime(Path root) throws IOException {
        library = new BlueprintLibrary(root.resolve("cards")); temporary = root.resolve("capture-temp");
        Files.createDirectories(temporary);
        try (DirectoryStream<Path> children = Files.newDirectoryStream(temporary)) {
            for (Path child : children) CaptureJob.deleteTemporary(child);
        }
        FMLCommonHandler.instance().bus().register(driver);
    }
    public void inspect(Path file, String[] args, net.minecraft.command.ICommandSender sender) {
        String[] fixedArgs = args.clone();
        executor.submit(() -> {
            String result;
            try { result = club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand.inspect(file, fixedArgs); }
            catch (IOException | RuntimeException e) { LOG.error("卡片检查失败：" + file, e); result = "卡片检查失败：" + e.getMessage(); }
            final String message = result;
            LOG.info("卡片检查：{}", message);
            messages.add(() -> sender.addChatMessage(new net.minecraft.util.ChatComponentText(message)));
        });
    }
    public BlueprintLibrary library() { return library; }
    public CaptureJob job(UUID id) { return jobs.get(id); }
    public CaptureJob capture(WorldServer world, CaptureRequest request) throws IOException {
        // 首轮只验证一个作业，完整多作业轮转留任务2；不建立每名玩家的业务限额。
        for (CaptureJob job : jobs.values()) if (!job.terminal()) throw new IOException("首轮开发链路已有捕获正在执行");
        jobs.entrySet().removeIf(entry -> entry.getValue().terminal());
        Path directory = temporary.resolve(request.id.toString()); Files.createDirectory(directory);
        CaptureJob job = new CaptureJob(request, new ForgeCaptureSource(world, request), adapter,
            () -> new BodyWriter(directory, request.sizeX(), request.sizeY(), request.sizeZ()),
            library, directory, executor, scheduler, (changed, failure) -> {
                if (failure == null) LOG.info("捕获 {} 阶段={} 批次={} 本体={}", changed.request.id, changed.state(), changed.batches(), changed.identity());
                else if (changed.identity() != null) LOG.warn("捕获 " + changed.request.id + " 已发布，临时清理失败", failure);
                else LOG.error("捕获 " + changed.request.id + " 失败", failure);
            });
        jobs.put(request.id, job); scheduler.add(job);
        LOG.info("捕获 {} 已接管 世界={} 范围=({},{},{})..({},{},{})", request.id, request.world,
            request.minX, request.minY, request.minZ, request.maxX, request.maxY, request.maxZ);
        return job;
    }
    public void close() {
        FMLCommonHandler.instance().bus().unregister(driver);
        for (CaptureJob job : jobs.values()) {
            try { job.stop(); } catch (IOException e) { LOG.error("停机清理捕获 " + job.request.id + " 失败", e); }
        }
        executor.shutdown(); jobs.clear(); messages.clear();
    }
}
