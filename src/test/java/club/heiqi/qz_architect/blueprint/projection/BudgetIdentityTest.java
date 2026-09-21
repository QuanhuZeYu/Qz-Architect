package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 覆盖跨会话预算误命中的真实来源，而非固定摘要字符串快照。 */
public class BudgetIdentityTest {

    @Test
    public void fullContentTransformPolicyAndEnvironmentParticipateInIdentity() {
        byte[] content = new byte[] { 1, 2, 3, 4, 5, 6 };
        String digest = BudgetIdentity.digest(content);
        String identity = BudgetIdentity.create(digest, OrthogonalTransform.identity(), "policy:v1", "env:v1");
        assertEquals(identity, BudgetIdentity.create(BudgetIdentity.digest(content.clone()),
            OrthogonalTransform.identity(), "policy:v1", "env:v1"));
        content[content.length - 1]++;
        assertFalse(identity.equals(BudgetIdentity.create(BudgetIdentity.digest(content),
            OrthogonalTransform.identity(), "policy:v1", "env:v1")));
        assertFalse(identity.equals(BudgetIdentity.create(digest,
            OrthogonalTransform.quarterTurnX(), "policy:v1", "env:v1")));
        assertFalse(identity.equals(BudgetIdentity.create(digest,
            OrthogonalTransform.identity(), "policy:v2", "env:v1")));
        assertFalse(identity.equals(BudgetIdentity.create(digest,
            OrthogonalTransform.identity(), "policy:v1", "env:v2")));
        assertThrows(IllegalArgumentException.class, () -> BudgetIdentity.create("header-only",
            OrthogonalTransform.identity(), "policy:v1", "env:v1"));
        assertThrows(IllegalArgumentException.class, () -> BudgetIdentity.create(digest,
            OrthogonalTransform.identity(), "policy:v1", null));
        assertFalse(BudgetIdentity.fingerprint(Arrays.asList("ab", "c"))
            .equals(BudgetIdentity.fingerprint(Arrays.asList("a", "bc"))));
    }

    @Test
    public void projectionCachesItsImmutableFullContentDigestAcrossCallerMutationAndRestart() throws Exception {
        byte[] content = new byte[] { 1, 2, 3, 4, 5, 6 };
        Projection projection = new Projection(1L, "owner", "Owner", 0, 0, 0, 0,
            OrthogonalTransform.identity(), LayerOrder.DEFAULT, PlacementMode.STRICT, false, content, 0L);
        String digest = projection.getQzbpDigest();
        content[0]++;
        projection.getQzbp()[0]++;
        assertSame(digest, projection.getQzbpDigest());
        Projection restarted = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(digest, restarted.getQzbpDigest());
    }
}
