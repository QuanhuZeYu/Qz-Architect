package club.heiqi.qz_architect.blueprint.ghost;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.BitSet;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;

public class GhostMeshTest {

    @Test
    public void meshRequiresCompleteQuadsAndKeepsVertexComponents() {
        GhostMesh.Builder builder = GhostMesh.builder();
        builder.vertex(1, 2, 3, 4, 5, 0.1F, 0.2F, 0.3F, 0.4F);

        assertThrows(IllegalStateException.class, builder::build);
        builder.vertex(6, 7, 8, 9, 10, 0.5F, 0.6F, 0.7F, 0.8F)
            .vertex(11, 12, 13, 14, 15, 0.2F, 0.3F, 0.4F, 0.5F)
            .vertex(16, 17, 18, 19, 20, 0.6F, 0.7F, 0.8F, 0.9F);
        GhostMesh mesh = builder.build();

        assertEquals(4, mesh.getVertexCount());
        assertEquals(1, mesh.getQuadCount());
        assertEquals(18.0F, mesh.get(3, 2), 0.0F);
        assertEquals(0.9F, mesh.get(3, 8), 0.0F);
    }

    @Test
    public void voxelMesherRemovesTheSharedFaceInsideOneCell() {
        BitSet one = new BitSet(CubicCell.VOLUME);
        one.set(CubicCell.localIndex(0, 0, 0));
        BitSet two = (BitSet) one.clone();
        two.set(CubicCell.localIndex(1, 0, 0));

        assertEquals(6, VoxelSurfaceMesher.mesh(one, 2, 1, 1, 0xFFFFFF, 1.0F).getQuadCount());
        assertEquals(10, VoxelSurfaceMesher.mesh(two, 2, 1, 1, 0xFFFFFF, 1.0F).getQuadCount());
    }

    @Test
    public void identityFrustumAcceptsTheClipCubeAndRejectsOutsideAabbs() {
        float[] identity = {
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0, 0, 0, 1
        };
        GhostFrustum frustum = GhostFrustum.from(identity, identity);

        assertTrue(frustum.intersects(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5));
        assertFalse(frustum.intersects(2, -0.5, -0.5, 3, 0.5, 0.5));
        assertThrows(IllegalArgumentException.class, () -> frustum.intersects(1, 0, 0, -1, 1, 1));
    }

    @Test
    public void cellCompilerExcludesPaddingAndPreservesUnsupportedSlots() {
        BlueprintState state = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"), new ContentId[0], new StateValue[0]);
        Blueprint blueprint = Blueprint.builder(new BlueprintHeader(ContentId.parse("test:ghost"), "Ghost", 17, 1, 1))
            .append(cellWith(state))
            .append(cellWith(state))
            .build();
        CellGhostMeshCompiler compiler = new CellGhostMeshCompiler(blueprint);
        GhostModelResolver resolver = (context, output) -> {
            if (context.getLocalX() != 0) {
                return false;
            }
            for (int vertex = 0; vertex < 4; vertex++) {
                output.vertex(vertex, 0, 0, 0, 0, 1, 1, 1, 1);
            }
            return true;
        };

        CellGhostMeshCompiler.Result first = compiler.compile(0, resolver);
        CellGhostMeshCompiler.Result second = compiler.compile(1, resolver);

        assertEquals(1, first.getMesh().getQuadCount());
        assertEquals(0, first.getUnsupportedCount());
        assertEquals(16, first.getRange().widthX());
        assertEquals(0, second.getMesh().getQuadCount());
        assertEquals(1, second.getUnsupportedCount());
        assertEquals(1, second.getRange().widthX());
        assertEquals(1, second.getUnsupported().cardinality());

        // 作用域裁剪：同一次编译按 cell-local 范围收窄，范围外的格既不进网格也不进不可表达计数。
        CellGhostMeshCompiler.Result scoped = compiler.compile(0, resolver, CellRange.of(0, 0, 0, 1, 1, 1));
        assertEquals(1, scoped.getMesh().getQuadCount());
        assertEquals(0, scoped.getUnsupportedCount());

        CellGhostMeshCompiler.Result excluded = compiler.compile(0, resolver, CellRange.of(1, 0, 0, 2, 1, 1));
        assertEquals(0, excluded.getMesh().getQuadCount());
        assertEquals(0, excluded.getUnsupportedCount());
    }

    @Test
    public void mixedCellTracksModelReadinessPerTargetNotPerBatch() {
        BlueprintState state = BlueprintState.content(LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"), new ContentId[0], new StateValue[0]);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) { ids.append(index < 3 ? 1 : 0); }
        Blueprint blueprint = Blueprint.builder(new BlueprintHeader(ContentId.parse("test:mixed_models"), "Mixed", 3, 1, 1))
            .append(new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze())).build();
        CellGhostMeshCompiler.Result result = new CellGhostMeshCompiler(blueprint).compile(0L, (context, mesh) -> {
            if (context.getLocalX() == 0L) {
                for (int vertex = 0; vertex < 4; vertex++) { mesh.vertex(vertex, 0, 0, 0, 0, 1, 1, 1, 1); }
                return true;
            }
            return context.getLocalX() == 1L;
        });
        assertEquals(1, result.getMesh().getQuadCount());
        assertTrue(result.getModeledPositions().get(0));
        assertFalse("解析器成功但没有产出几何，仍需 marker", result.getModeledPositions().get(1));
        assertFalse("同批次其它目标有模型不能隐藏不支持目标", result.getModeledPositions().get(2));
    }

    @Test
    public void cellCompilerHonorsAuthoritativeVisibleMask() {
        BlueprintState state = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"), new ContentId[0], new StateValue[0]);
        Blueprint blueprint = Blueprint.builder(new BlueprintHeader(ContentId.parse("test:mask"), "Mask", 2, 1, 1))
            .append(cellWith(state))
            .build();
        CellGhostMeshCompiler compiler = new CellGhostMeshCompiler(blueprint);
        GhostModelResolver resolver = (context, output) -> {
            for (int vertex = 0; vertex < 4; vertex++) {
                output.vertex(vertex, 0, 0, 0, 0, 1, 1, 1, 1);
            }
            return true;
        };
        BitSet visible = new BitSet(CubicCell.VOLUME);
        visible.set(CubicCell.localIndex(0, 0, 0));

        CellGhostMeshCompiler.Result result = compiler.compile(0, resolver,
            CellRange.of(0, 0, 0, 2, 1, 1), visible);

        assertEquals("满足位置不能进入 MISSING 模型 mesh", 1, result.getMesh().getQuadCount());
    }

    @Test
    public void ignoredPositionsAreNotRenderedAsGhosts() {
        BlueprintState state = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"), new ContentId[0], new StateValue[0]);
        // 尺寸必须是 2（不是 1）：localIndex 1 的格只有在有效范围内才会被编译，否则用例没有判别力。
        Blueprint blueprint = Blueprint.builder(new BlueprintHeader(ContentId.parse("test:ghost_kinds"), "Ghost", 2, 1, 1))
            .append(cellWithIgnoredPosition(state))
            .build();
        CellGhostMeshCompiler compiler = new CellGhostMeshCompiler(blueprint);
        GhostModelResolver resolver = (context, output) -> {
            for (int vertex = 0; vertex < 4; vertex++) {
                output.vertex(vertex, 0, 0, 0, 0, 1, 1, 1, 1);
            }
            return true;
        };

        CellGhostMeshCompiler.Result result = compiler.compile(0, resolver);

        // 明确忽略的位置原状态仍占调色板；不拦就会渲染成第二个 quad，与服务端拒绝安装它矛盾。
        assertEquals("明确忽略的位置不得进入全息网格", 1, result.getMesh().getQuadCount());
    }

    /** 一个 cell：localIndex 0 普通观察、localIndex 1 明确忽略（原状态仍占调色板）。 */
    private static CubicCell cellWithIgnoredPosition(BlueprintState state) {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 || index == 1 ? 1 : 0);
        }
        BlueprintContent original = new BlueprintContent(state, new ComponentData[0]);
        return new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze(),
            new int[0], new ComponentData[0][],
            new CaptureCell[] { CaptureCell.ignored(1, CaptureIgnoreReason.undeterminedFluid(original,
                "流体处于流动状态，只有可证明的源流体才能被捕获")) });
    }

    private static CubicCell cellWith(BlueprintState state) {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 ? 1 : 0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze());
    }
}
