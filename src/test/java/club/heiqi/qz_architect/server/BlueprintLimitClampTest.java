package club.heiqi.qz_architect.server;

import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

/**
 * 客户端蓝图大小偏好必须夹取后才进运行态，且服务端上限改动后按同一份意愿值重夹。
 *
 * <p>本测替代一次实机往返：三条夹取语义（请求大于上限、请求小于上限、上限下调后重夹）在纯 JVM 层
 * 就能定死，不必起服务端；同时防住「重夹把客户端意愿写没」这类真实回归。</p>
 */
public class BlueprintLimitClampTest {

    @Test
    public void requestAboveServerLimitIsClampedToServerLimit() {
        Assert.assertEquals(4096, BlueprintLimitClamp.clamp(10000, 4096));
    }

    @Test
    public void requestBelowServerLimitIsPreserved() {
        Assert.assertEquals(1024, BlueprintLimitClamp.clamp(1024, 4096));
    }

    @Test
    public void missingOrNonPositiveRequestFallsBackToServerLimit() {
        Assert.assertEquals(4096, BlueprintLimitClamp.clamp(0, 4096));
        Assert.assertEquals(4096, BlueprintLimitClamp.clamp(-1, 4096));
    }

    @Test
    public void unavailableServerLimitNeverWidensTheRequest() {
        Assert.assertEquals(BlueprintLimitClamp.UNAVAILABLE, BlueprintLimitClamp.clamp(1024, 0));
    }

    @Test
    public void loweringServerLimitReclampsTheSameRequest() {
        PlayerBlueprintLimitState state = new PlayerBlueprintLimitState(UUID.randomUUID());
        state.acceptRequest(10000, 8192);
        Assert.assertEquals(8192, state.getEffectiveMaxBytes());

        Assert.assertEquals(4096, state.revalidate(4096));
        Assert.assertEquals(4096, state.getEffectiveMaxBytes());
        Assert.assertEquals(10000, state.getRequestedMaxBytes());
    }

    @Test
    public void raisingServerLimitStaysWithinClientPreference() {
        PlayerBlueprintLimitState state = new PlayerBlueprintLimitState(UUID.randomUUID());
        state.acceptRequest(1024, 512);
        Assert.assertEquals(512, state.getEffectiveMaxBytes());

        Assert.assertEquals(1024, state.revalidate(4096));
    }
}
