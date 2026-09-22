package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 无宿主字段的真实分配、收费和退款回归。 */
public class MaterialIdentityRequirementTest {
    private static final ContentId A = ContentId.parse("test:a"), B = ContentId.parse("test:b");
    private static final SchemaRef FORMAT = new SchemaRef(ContentId.parse("test:material"), 3);
    private static MaterialIdentity identity(boolean a,boolean b) {
        java.util.List<ComponentData> components = new java.util.ArrayList<ComponentData>();
        if (a) components.add(new ComponentData(A,FORMAT,null,new byte[] { 1 }));
        if (b) components.add(new ComponentData(B,FORMAT,null,new byte[] { 2 }));
        return new MaterialIdentity(new BlueprintContent(BlueprintState.content(FORMAT,ContentId.parse("test:asset"),
            new ContentId[0],new StateValue[0]),components.toArray(new ComponentData[components.size()])));
    }
    @Test public void identityEqualityNeverContainsWildcardSemantics() {
        MaterialIdentity plain = identity(false,false), tagged = identity(true,false);
        assertFalse(plain.equals(tagged));
        assertTrue(MaterialRequirement.matching(plain).matches(tagged));
        assertFalse(MaterialRequirement.exact(plain).matches(tagged));
        assertFalse(MaterialRequirement.matching(tagged,A).matches(plain));
        assertEquals(tagged,identity(true,false));
        assertEquals(tagged.hashCode(),identity(true,false).hashCode());
    }
    @Test public void augmentingAllocationDoesNotStrandAnOverlappingRequirement() {
        MaterialIdentity both = identity(true,true), onlyA = identity(true,false);
        MaterialRequirement a = MaterialRequirement.matching(both,A), b = MaterialRequirement.matching(both,B);
        Map<MaterialRequirement, Long> requests = new LinkedHashMap<MaterialRequirement, Long>();
        requests.put(a,1L); requests.put(b,1L);
        Map<MaterialIdentity, Long> stock = new LinkedHashMap<MaterialIdentity, Long>();
        stock.put(both,1L); stock.put(onlyA,1L);
        MaterialAllocation plan = MaterialAllocation.plan(requests,stock);
        assertTrue(plan.missing().isEmpty());
        assertEquals(Collections.singletonMap(onlyA,1L),plan.forRequirement(a));
        assertEquals(Collections.singletonMap(both,1L),plan.forRequirement(b));
        stock.remove(onlyA);
        plan = MaterialAllocation.plan(requests,stock);
        long missing = 0L; for (long amount : plan.missing().values()) missing += amount;
        assertEquals(1L,missing);
    }
    @Test public void wildcardChargeReceiptRefundsTheActualExactAsset() {
        MaterialIdentity plain = identity(false,false), tagged = identity(true,true);
        MaterialRequirement required = MaterialRequirement.matching(plain);
        MaterialBuffer buffer = new MaterialBuffer(); buffer.deposit(tagged,3L);
        assertTrue(buffer.reserve(required,2L));
        UnitChargeReceipt receipt = buffer.consumeReserved(7L,Collections.singletonMap(required,1L));
        assertEquals(Collections.singletonMap(tagged,1L),receipt.getChargedAmounts());
        assertEquals(0L,buffer.amountOf(plain)); assertEquals(2L,buffer.amountOf(tagged));
        assertTrue(buffer.refundConsumed(receipt,receipt.getChargedAmounts()));
        assertEquals(3L,buffer.amountOf(tagged)); assertEquals(0L,buffer.netConsumedTotal());
        assertEquals(1L,buffer.reservedOf(required));
        buffer.releaseAllReservations(); assertEquals(3L,buffer.availableOf(tagged));
    }
}
