package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpreter;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Member;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 材料需求读取预览与安装共用的内容解释；物品产物只在真实安装完成后返还。 */
public final class ForgeBlockMaterialDemand {

    private static final SpatialTransform SOURCE = SpatialTransform.identity(1, 1, 1);
    private volatile long revision = Long.MIN_VALUE;

    /** 宿主在查询前按共同注册版本更新；各回调只持有当轮快照，后台解算不混读新旧能力。 */
    public void refresh(MaterialDemandResolver resolver) {
        if (current()) return;
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        club.heiqi.qz_architect.core.content.ContentSemantics fixed = host.semantics();
        MaterialDemandResolver.Capability capability = new MaterialDemandResolver.Capability() {

            @Override
            public Resolution resolve(Unit unit) throws IOException {
                return ForgeBlockMaterialDemand.resolve(unit, fixed, host);
            }

            @Override
            public Interpreter interpreter() {
                return fixed;
            }

            @Override
            public boolean positionDependent(ContentRecord record) throws IOException {
                if (fixed.requiresSource(record)) return true;
                Interpretation content = fixed.interpret(record, SOURCE);
                return content != null && content.hasCompanion;
            }

            @Override
            public Resolution resolveAt(ContentReader reader, long x, long y, long z, Unit unit) throws IOException {
                if (unit.target != null) return ForgeBlockMaterialDemand.resolve(unit, fixed, host);
                Target target = ConstructionTargets
                    .resolve(reader, new Target(x, y, z, unit.content.ref), unit.content, fixed, SOURCE);
                List<Target> group = target.members.isEmpty() ? Collections.singletonList(target) : target.members;
                List<Member> members = new ArrayList<>(group.size());
                List<Interpretation> contents = new ArrayList<>(group.size());
                for (Target member : group) {
                    members.add(
                        new Member(
                            member.x,
                            member.y,
                            member.z,
                            member.interpretation == null ? "" : member.interpretation.role,
                            member.content));
                    contents.add(member.interpretation);
                }
                Resolution result = resolveGroup(members, contents, host);
                // 独立格位会分别访问主从成员；组成完整后仅主成员承担成本，正式组合仍只解算一次。
                return result.resolved && !ContentRecord.COMPOSITE.equals(unit.content.ref.partition)
                    && target.interpretation != null
                    && !target.interpretation.primary() ? Resolution.empty() : result;
            }
        };
        for (String identity : fixed.identities()) {
            registerDefault(resolver, ContentRecord.ENTRY, identity, capability);
            registerDefault(resolver, ContentRecord.COMPOSITE, identity, capability);
        }
        for (String identity : club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.IDENTITIES)
            registerDefault(resolver, ContentRecord.ENTITY, identity, capability);
        for (String identity : club.heiqi.qz_architect.content.vanilla.VanillaVehicles.IDENTITIES)
            registerDefault(resolver, ContentRecord.ENTITY, identity, capability);
        registerDefault(resolver, ContentRecord.ENTITY, club.heiqi.qz_architect.content.etfuturum.EtFuturumBoats.BOAT, capability);
        registerDefault(resolver, ContentRecord.ENTITY, "qz:entity", capability);
        registerDefault(resolver, ContentRecord.ENTITY, "forge:entity_source", capability);
        // 历史替换件 ENTRY 经同一解释器读取来源凭据，不为原始宿主身份另立材料语义。
        registerDefault(resolver, ContentRecord.ENTRY, ForgeBeaconReplacement.HOST, capability);
        registerDefault(resolver, ContentRecord.SOURCE, "forge:block_source", capability);
        revision = host.revision();
    }

    private static void registerDefault(MaterialDemandResolver resolver, String partition, String identity,
        MaterialDemandResolver.Capability capability) {
        String provider = resolver.provider(partition, identity);
        if (provider == null || provider.equals("qz:blocks"))
            resolver.register(partition, identity, "qz:blocks", provider, capability);
    }

    public boolean current() {
        return revision == ForgeBlockContent.currentRevision();
    }

    private static Resolution resolve(Unit unit, club.heiqi.qz_architect.core.content.ContentSemantics fixed, ForgeBlockContent host)
        throws IOException {
        if (unit.target != null) {
            Target target = unit.target;
            List<Target> group = target.members.isEmpty() ? Collections.singletonList(target) : target.members;
            List<Member> members = new ArrayList<>();
            List<Interpretation> contents = new ArrayList<>();
            for (Target member : group) {
                members.add(new Member(member.x, member.y, member.z, "", member.content));
                contents.add(member.interpretation);
            }
            Resolution result = resolveGroup(members, contents, host);
            return result.resolved && target.interpretation != null && !target.interpretation.primary()
                ? Resolution.empty() : result;
        }
        if (unit.members.isEmpty()) {
            Interpretation content = fixed.interpret(unit.content, SOURCE);
            return fixed.requiresSource(unit.content) || content != null && content.hasCompanion
                ? Resolution.unresolved()
                : resolve(content, host);
        }
        List<Interpretation> contents = new ArrayList<>(unit.members.size());
        for (Member member : unit.members) contents.add(fixed.interpret(member.content, SOURCE));
        return resolveGroup(unit.members, contents, host);
    }

    private static Resolution resolveGroup(List<Member> members, List<Interpretation> contents, ForgeBlockContent host) throws IOException {
        List<MaterialDemand.Row> rows = new ArrayList<>();
        boolean resolved = true;
        List<MaterialDemand.Row> additional = new ArrayList<>();
        for (int index = 0; index < members.size(); index++) {
            Interpretation content = contents.get(index);
            if (content != null && content.hasCompanion && !hasCompanion(members, contents, index))
                return Resolution.unresolved();
            Resolution result = resolve(content, host);
            resolved &= result.resolved;
            rows.addAll(result.rows);
            additional.addAll(result.separated ? result.additional : result.rows);
            if (rows.size() > MaterialDemand.MAX_ROWS) throw new IOException("组成材料超过单元额度");
        }
        return new Resolution(rows, resolved, additional);
    }

    private static boolean hasCompanion(List<Member> members, List<Interpretation> contents, int index) {
        Member member = members.get(index);
        Interpretation content = contents.get(index);
        for (int other = 0; other < members.size(); other++) {
            Member candidate = members.get(other);
            if (content.matchesCompanion(
                contents.get(other),
                candidate.x - member.x,
                candidate.y - member.y,
                candidate.z - member.z)) return true;
        }
        return false;
    }

    private static Resolution resolve(Interpretation content, ForgeBlockContent host) throws IOException {
        if (content == null) return Resolution.unresolved();
        List<MaterialDemand.Row> rows = new ArrayList<>();
        try {
            List<Material> materials = club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.IDENTITIES.contains(content.identity)
                ? ForgePlaceableEntityInput.materials(content)
                : club.heiqi.qz_architect.content.vanilla.VanillaVehicles.IDENTITIES.contains(content.identity)
                    ? ForgeVehicleInput.materials(content)
                    : club.heiqi.qz_architect.content.etfuturum.EtFuturumBoats.BOAT.equals(content.identity)
                        ? club.heiqi.qz_architect.platform.forge.construction.ForgeEtFuturumBoatHost.materials()
                        : host.materials(content);
            for (Material material : materials)
                rows.add(new MaterialDemand.Row(material.identity, material.damage, material.count, material.data()));
        } catch (ForgeBlockContent.HostEncodingGap gap) { return Resolution.unresolved(); }
        List<MaterialDemand.Row> additional = new ArrayList<>();
        boolean inventoryResolved = true;
        {
            club.heiqi.qz_architect.core.content.SemanticValue inventory = club.heiqi.qz_architect.content.vanilla.InventoryConstruction.inventory(content.state);
            if (inventory != null) {
                Resolution result = club.heiqi.qz_architect.content.vanilla.InventoryMaterialDemand
                    .resolveInventory(inventory, ForgeInventoryMaterialItems::resolve);
                rows.addAll(result.rows);
                additional.addAll(result.rows);
                inventoryResolved &= result.resolved;
            }
        }
        club.heiqi.qz_architect.core.content.SemanticValue record = club.heiqi.qz_architect.core.content.SemanticFields
            .get(content.state, "record_item");
        if (record != null) {
            MaterialDemand.Row row = ForgeInventoryMaterialItems.resolve(record);
            if (row == null) inventoryResolved = false;
            else {
                rows.add(row);
                additional.add(row);
            }
        }
        club.heiqi.qz_architect.core.content.SemanticValue fluids = club.heiqi.qz_architect.core.content.SemanticFields
            .get(content.state, "fluids");
        if (fluids != null && !fluids.propertyValues()
            .isEmpty()) inventoryResolved = false;
        return new Resolution(
            Collections.unmodifiableList(rows),
            inventoryResolved && content.semanticComplete
                && club.heiqi.qz_architect.core.content.SemanticFields.get(content.state, "material_gap") == null,
            additional);
    }
}
