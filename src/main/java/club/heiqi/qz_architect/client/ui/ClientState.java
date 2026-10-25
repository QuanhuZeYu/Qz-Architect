package club.heiqi.qz_architect.client.ui;

import java.util.Objects;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;

/**
 * 客户端业务事实到 UILib 域的适配。页面内跟踪正式 Signal，域外只读最后发布的不可变事实；
 * 不模拟旧调度器，也不在绘制期间推进状态。后台更新经 ArchitectClientRuntime 归主线程。
 */
public final class ClientState<T> implements ReadableSignal<T> {
    private final Signal<T> signal;
    private volatile T published;

    private ClientState(T initial) {
        published = initial;
        signal = ArchitectClientRuntime.create(() -> ArchitectClientRuntime.domain().signal(initial));
    }

    public static <T> ClientState<T> create(T initial) { return new ClientState<>(initial); }

    @Override
    public T get() { return ArchitectClientRuntime.entered() ? signal.get() : published; }

    public void set(T next) {
        if (ArchitectClientRuntime.entered() && Objects.equals(published, next)) return;
        ArchitectClientRuntime.execute(() -> {
            if (!Objects.equals(published, next)) {
                signal.set(next);
                published = next;
            }
        });
    }
}
