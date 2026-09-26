package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;

/** 以保存后的冲突观察替代跨 tick 改动世界的实机捕获；检查只能诊断，不能补件。 */
public class CaptureRecoveryInspectorTest {
    private static final ContentId ID = ContentId.parse("content_test:host");
    private static final ContentId PART = ContentId.parse("content_test:observed");
    private static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("content_test:recovery"), 0);
    private static final ContentId OWNER = ContentId.parse("content_test:recovery_rules");

    @Test public void fileInspectionValidatesBeforeReadingAndClosesOnCompletionOrCorruption() throws Exception {
        try (MinecraftContentRulesTest.HostRegistry host = new MinecraftContentRulesTest.HostRegistry()) {
            MinecraftContentRules rules = rules(host, null);
            BlueprintHeader header = new BlueprintHeader(ID, "保存检查", 3, 1, 1);
            BlueprintContent[] observed = { content(0), content(3), content(4) };
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DenseBlueprintCellSource source = new DenseBlueprintCellSource(header,
                (x,y,z) -> observed[(int) x], rules.policy());
            QzbpCodec.write(header, source::getCell, bytes, rules.policy());
            java.nio.file.Path file = java.nio.file.Files.createTempFile("qz-capture-recovery", ".qzbp");
            try {
                java.nio.file.Files.write(file, bytes.toByteArray());
                try (CaptureRecoveryInspector inspector = CaptureRecoveryInspector.open(file, new byte[0], rules, 1)) {
                    inspector.advance(() -> false);
                    assertEquals(0, inspector.inspectedPositions());
                    inspector.advance(() -> true);
                    assertEquals("校验阶段不得把未完成的索引用作随机读取", 0, inspector.inspectedPositions());
                    while (!inspector.isComplete()) inspector.advance(() -> true);
                    assertEquals(3, inspector.inspectedPositions());
                    assertEquals(2, inspector.affectedPositions());
                }
                assertArrayEquals("检查不得改写观察", bytes.toByteArray(), java.nio.file.Files.readAllBytes(file));
                java.nio.file.Files.write(file, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND);
                try (CaptureRecoveryInspector inspector = CaptureRecoveryInspector.open(file, new byte[0], rules, 1)) {
                    try {
                        while (!inspector.isComplete()) inspector.advance(() -> true);
                        fail("损坏档案不能降为恢复能力诊断");
                    } catch (IOException expected) { assertEquals(0, inspector.inspectedPositions()); }
                }
            } finally { java.nio.file.Files.delete(file); }
        }
    }

    @Test public void savedConflictingMembersRemainUnchangedAndDiagnosticsAreBounded() throws Exception {
        try (MinecraftContentRulesTest.HostRegistry host = new MinecraftContentRulesTest.HostRegistry()) {
            MinecraftContentRules rules = rules(host, null);
            BlueprintHeader header = new BlueprintHeader(ID, "跨时刻观察", 3, 1, 1);
            BlueprintContent[] observed = { content(0), content(3), content(4) };
            try (IndexedBlueprint saved = saved(header, observed, rules)) {
                CaptureRecoveryInspector inspector = new CaptureRecoveryInspector(saved, rules, 1);
                inspector.advance(() -> false);
                assertEquals(0, inspector.inspectedPositions());
                while (!inspector.isComplete()) inspector.advance(() -> true);
                assertEquals(3, inspector.inspectedPositions());
                assertEquals(2, inspector.affectedPositions());
                assertEquals(1, inspector.diagnostics().size());
                assertEquals(0, inspector.diagnostics().get(0).getSourceIndex());
                assertEquals("assembly", inspector.diagnostics().get(0).getStage());
                BlueprintStateCursor stored = new BlueprintStateCursor(saved);
                for (int i = 0; i < observed.length; i++) assertEquals(observed[i], stored.getContent(i));
            }
            try (IndexedBlueprint saved = saved(new BlueprintHeader(ID, "选区截断", 1, 1, 1),
                new BlueprintContent[] { content(0) }, rules)) {
                CaptureRecoveryInspector inspector = new CaptureRecoveryInspector(saved, rules, 2);
                while (!inspector.isComplete()) inspector.advance(() -> true);
                assertEquals(1, inspector.affectedPositions());
                assertTrue(inspector.diagnostics().get(0).getReason().contains("outside"));
                assertEquals(content(0), new BlueprintStateCursor(saved).getContent(0));
            }
        }
    }

    @Test public void refusedRestorationRetainsClassificationAndFailureRetainsCause() throws Exception {
        try (MinecraftContentRulesTest.HostRegistry host = new MinecraftContentRulesTest.HostRegistry()) {
            for (ConversionResult<ResolvedBlockState> refusal : java.util.Arrays.asList(
                ConversionResult.<ResolvedBlockState>unclaimed(),
                ConversionResult.<ResolvedBlockState>unsupported("缺少运行上下文"),
                ConversionResult.lossy(new ResolvedBlockState(host.block, 0), Collections.singletonList(PART), "将丢失状态"))) {
                MinecraftContentRules rules = rules(host, refusal);
                try (IndexedBlueprint saved = saved(new BlueprintHeader(ID, "拒绝恢复", 1, 1, 1),
                    new BlueprintContent[] { content(4) }, rules)) {
                    CaptureRecoveryInspector inspector = new CaptureRecoveryInspector(saved, rules, 1);
                    while (!inspector.isComplete()) inspector.advance(() -> true);
                    assertEquals(1, inspector.affectedPositions());
                    assertTrue(inspector.diagnostics().get(0).getReason().contains(refusal.kind().name()));
                }
            }
            IOException cause = new IOException("真实编码失败");
            MinecraftContentRules rules = rules(host, ConversionResult.failed(cause));
            try (IndexedBlueprint saved = saved(new BlueprintHeader(ID, "硬失败", 1, 1, 1),
                new BlueprintContent[] { content(4) }, rules)) {
                CaptureRecoveryInspector inspector = new CaptureRecoveryInspector(saved, rules, 1);
                assertSame(cause, assertThrows(IOException.class, () -> inspector.advance(() -> true)).getCause());
            }
        }
    }
    private static IndexedBlueprint saved(BlueprintHeader header, BlueprintContent[] content, MinecraftContentRules rules) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DenseBlueprintCellSource source = new DenseBlueprintCellSource(header, (x,y,z) -> content[(int) x], rules.policy());
        QzbpCodec.write(header, source::getCell, bytes, rules.policy());
        IndexedBlueprint saved = new IndexedBlueprint(bytes.toByteArray(), rules.policy());
        while (!saved.isReady()) saved.advance();
        return saved;
    }
    private static BlueprintContent content(int observed) {
        return new BlueprintContent(BlueprintState.content(SCHEMA, ID, new ContentId[] { PART },
            new StateValue[] { StateValue.integer(observed) }), new ComponentData[0]);
    }
    private static int value(BlueprintContent content) { return (int) content.getState().getPropertyValue(0).getInteger(); }
    private static MinecraftContentRules rules(MinecraftContentRulesTest.HostRegistry host,
        ConversionResult<ResolvedBlockState> refusal) {
        ContributionRegistry registry = new ContributionRegistry();
        MinecraftContributions.registerVanilla(registry);
        registry.register(OWNER, MinecraftContentCapabilities.TRANSFORM, () -> binding(
            MinecraftContentCapabilities.TRANSFORM, (source, transform) -> ConversionResult.supported(source)));
        registry.register(OWNER, MinecraftContentCapabilities.RESOLVE, () -> binding(
            MinecraftContentCapabilities.RESOLVE, source -> refusal == null
                ? ConversionResult.supported(new ResolvedBlockState(host.block, 0)) : refusal));
        registry.register(OWNER, MinecraftContentCapabilities.RELATIONS, () -> binding(
            MinecraftContentCapabilities.RELATIONS, new ContentRelations() {
                public RelativeOffset partner(BlueprintContent content) {
                    return value(content) >= 4 ? null : new RelativeOffset(value(content) % 2 == 0 ? 1 : -1, 0, 0);
                }
                public RelativeOffset groupPartner(BlueprintContent content) { return partner(content); }
                public boolean compatible(BlueprintContent a, BlueprintContent b) { return value(a) / 2 == value(b) / 2; }
                public boolean canonicalAnchor(BlueprintContent content) { return value(content) % 2 == 0; }
            }));
        registry.freeze();
        return new MinecraftContentRules(registry.snapshot());
    }
    private static <T> BoundContribution<T> binding(Capability<T> capability, T implementation) {
        return new BoundContribution<T>(new ContributionDescriptor<T>(OWNER, capability,
            ContentSelection.indexed(Collections.singletonList(ID)), SchemaRange.exactly(SCHEMA), 10,
            "capture-recovery", ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation);
    }
}
