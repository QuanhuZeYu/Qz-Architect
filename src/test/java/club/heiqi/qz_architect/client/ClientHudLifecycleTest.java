package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import java.lang.reflect.Field;
import org.junit.Test;
import club.heiqi.qz_architect.ClientProxy;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReactiveScheduler;
import club.heiqi.uilib.ui.reactive.Signal;

/** 真正调用装配关闭路径，dirty 派生不能在资源释放后继续访问控制器。 */
public class ClientHudLifecycleTest {
    @Test public void shutdownDisposesDirtyRootDerivationsBeforeTheyCanReenter() throws Exception {
        ClientProxy proxy = new ClientProxy();
        Owner owner = new Owner();
        Field field = ClientProxy.class.getDeclaredField("hudOwner");
        field.setAccessible(true); field.set(proxy, owner);
        Signal<Integer> revision = Signal.create(0);
        int[] calls = { 0 };
        owner.run(() -> Computed.create(() -> { revision.get(); return ++calls[0]; }));
        ReactiveScheduler.get().flush();
        assertEquals(1, calls[0]);
        revision.set(1);
        proxy.clientStopping();
        ReactiveScheduler.get().flush();
        assertEquals(1, calls[0]);
        proxy.clientStopping();
        ReactiveScheduler.get().flush();
        assertEquals(1, calls[0]);
    }
}
