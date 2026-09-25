package club.heiqi.qz_architect.client.placement;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.BlueprintContentCursor;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;

/**
 * 打开蓝图的有界作业。仅文件读取/解码进入工作线程，注册表解析和状态迁移留在客户端线程。
 * 一次只运行一个解码，最多等待一个新请求；取消会移除排队任务，迟到的结果不再交付。
 */
public final class PendingBlueprintOpen {

    public enum State { READING, VALIDATING, READY, FAILED, CANCELLED }

    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1), runnable -> {
            Thread thread = new Thread(runnable, "Qz-Architect blueprint reader");
            thread.setDaemon(true);
            return thread;
        });

    private final FutureTask<BlueprintFileLoader.LoadedBlueprint> read;
    private final MinecraftContentRules rules;
    private State state = State.READING;
    private BlueprintFileLoader.LoadedBlueprint loaded;
    private BlueprintContentCursor validation;

    public PendingBlueprintOpen(BlueprintFileLoader loader, BlueprintFileLoader.Entry entry,
        BlueprintDecodePolicy policy, MinecraftContentRules rules) {
        this.rules = rules;
        // 闭包只持有不可变输入和文件读取器，不捕获世界、屏幕或本作业。
        read = new FutureTask<>(() -> loader.load(entry, policy));
        IO.execute(read);
    }

    public State state() { return state; }
    public MinecraftContentRules rules() { return rules; }
    public BlueprintFileLoader.LoadedBlueprint loaded() { return loaded; }

    /** 不等待后台任务；校验至少推进一个内容或 cell，再检查软截止时间。 */
    public void advance(long deadlineNanos) throws IOException {
        try {
            if (state == State.READING) {
                if (!read.isDone()) return;
                loaded = read.get();
                validation = new BlueprintContentCursor(loaded.getBlueprint());
                state = State.VALIDATING;
            }
            if (state != State.VALIDATING) return;
            do {
                BlueprintContent content = validation.nextInCell();
                if (content != null && rules.resolve(content) == null) {
                    throw new IOException("Unsupported blueprint content");
                }
                if (validation.isDone()) {
                    validation = null;
                    state = State.READY;
                    return;
                }
            } while (System.nanoTime() - deadlineNanos < 0L);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            state = State.FAILED;
            throw new IOException("Interrupted while opening blueprint", failure);
        } catch (ExecutionException failure) {
            state = State.FAILED;
            Throwable cause = failure.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("Could not decode blueprint", cause);
        } catch (IOException | RuntimeException | LinkageError failure) {
            state = State.FAILED;
            throw failure;
        }
    }

    public void cancel() {
        state = State.CANCELLED;
        read.cancel(true);
        IO.remove(read);
        loaded = null;
        validation = null;
    }
}
