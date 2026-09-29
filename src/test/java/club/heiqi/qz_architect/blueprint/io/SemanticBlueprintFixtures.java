package club.heiqi.qz_architect.blueprint.io;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 任务五共用的语义蓝图夹具，覆盖未知 schema、组件和来源代。 */
final class SemanticBlueprintFixtures {
    private SemanticBlueprintFixtures() {}

    static SourceManifest source() {
        Map<String, String> mods = new LinkedHashMap<String, String>();
        mods.put("minecraft", "1.7.10");
        mods.put("qz_architect", "test-contract");
        EnvironmentManifest environment = EnvironmentManifest.known(
            "1.7.10", "Forge", "10.13.4.1614", mods);
        SourceManifest.AdapterUse adapter = new SourceManifest.AdapterUse(
            ContentId.parse("qz_architect:vanilla"), "vanilla-state-v1",
            Arrays.asList(new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0)));
        return new SourceManifest(SourceManifest.CaptureOrigin.DEDICATED_SERVER,
            environment, Arrays.asList(adapter), 37L);
    }

    static Blueprint blueprint() {
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("qz_architect:semantic-fixture"), "语义夹具", 17, 1, 1,
            0, 0, 0);
        Blueprint.Builder builder = Blueprint.builder(header).source(source());
        builder.append(cellWithUnknownComponent());
        builder.append(emptyCell());
        return builder.build();
    }

    static BlueprintState unknownState() {
        return BlueprintState.content(
            new SchemaRef(ContentId.parse("future:unknown-schema"), 9),
            ContentId.parse("future:unknown-block"),
            new ContentId[] { ContentId.parse("future:property") },
            new StateValue[] { StateValue.token("opaque-value") });
    }

    static ComponentData unknownComponent() {
        return new ComponentData(
            ContentId.parse("future:unknown-component"),
            new SchemaRef(ContentId.parse("future:component-schema"), 4),
            "future-native-v4", new byte[] { 3, 1, 4, 1, 5, 9 });
    }

    static CubicCell cellWithUnknownComponent() {
        BlueprintState known = BlueprintState.content(
            new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0),
            ContentId.parse("minecraft:stone"),
            new ContentId[0], new StateValue[0]);
        BlueprintState[] palette = new BlueprintState[] {
            BlueprintState.empty(), known, unknownState()
        };
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.length);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 ? 1 : index == 1 ? 2 : 0);
        }
        return new CubicCell(palette, ids.freeze(), new int[] { 1 },
            new ComponentData[][] { new ComponentData[] { unknownComponent() } });
    }

    static Blueprint blueprintWithCaptureGaps() {
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("qz_architect:capture-fixture"), "捕获夹具", 16, 16, 16, 0, 0, 0);
        Blueprint.Builder builder = Blueprint.builder(header).source(source());
        builder.append(cellWithCaptureGaps());
        return builder.build();
    }

    static Blueprint blueprintWithObservedCapture(BlueprintContent content) {
        return blueprintWithObservedCaptures(content, null);
    }

    /** 同一 cell 内两条观察捕获记录：用于验证捕获载荷预算在整个 cell 上共享。 */
    static Blueprint blueprintWithObservedCaptures(BlueprintContent first, BlueprintContent second) {
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("qz_architect:observed-capture"), "观察捕获夹具", 16, 16, 16, 0, 0, 0);
        BlueprintState[] palette = new BlueprintState[] { BlueprintState.empty() };
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.length);
        for (int index = 0; index < CubicCell.VOLUME; index++) ids.append(0);
        CaptureCell[] captures = second == null
            ? new CaptureCell[] { CaptureCell.observed(0, first) }
            : new CaptureCell[] { CaptureCell.observed(0, first), CaptureCell.observed(1, second) };
        CubicCell cell = new CubicCell(palette, ids.freeze(), new int[0], new ComponentData[0][0], captures);
        return Blueprint.builder(header).source(source()).append(cell).build();
    }

    static BlueprintContent nestedUnknownContent(int levels) {
        BlueprintContent current = contentWithComponentPayload(0);
        for (int level = 0; level < levels; level++) {
            current = BlueprintContent.unknown(source(),
                CaptureIgnoreReason.unknownSchema(current, "嵌套未知 schema"),
                CaptureCompleteness.complete(1L));
        }
        return current;
    }

    static BlueprintContent contentWithComponentPayload(int payloadBytes) {
        BlueprintState state = BlueprintState.content(
            new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0),
            ContentId.parse("minecraft:stone"), new ContentId[0], new StateValue[0]);
        Map<ContentId, ComponentData> components = new LinkedHashMap<ContentId, ComponentData>();
        if (payloadBytes > 0) {
            components.put(ContentId.parse("minecraft:block_entity"), new ComponentData(
                ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null,
                new byte[payloadBytes]));
        }
        return BlueprintContent.state(state, components, source(), CaptureCompleteness.complete(1L));
    }

    static CubicCell cellWithCaptureGaps() {
        BlueprintState known = BlueprintState.content(
            new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0),
            ContentId.parse("minecraft:stone"), new ContentId[0], new StateValue[0]);
        BlueprintState fluid = BlueprintState.content(
            new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0),
            ContentId.parse("minecraft:water"), new ContentId[0], new StateValue[0]);
        BlueprintState[] palette = new BlueprintState[] {
            BlueprintState.empty(), known, unknownState(), fluid
        };
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.length);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 1 ? 1 : index == 2 ? 2 : index == 3 ? 3 : 0);
        }
        CaptureCell[] captures = new CaptureCell[] {
            CaptureCell.unobserved(0, "读取状态失败"),
            CaptureCell.ignored(3, CaptureIgnoreReason.undeterminedFluid(
                BlueprintContent.state(fluid, Collections.<ContentId, ComponentData>emptyMap(),
                    source(), CaptureCompleteness.complete(1L)), "无法证明为源流体"))
        };
        return new CubicCell(palette, ids.freeze(), new int[] { 1 },
            new ComponentData[][] { new ComponentData[] { unknownComponent() } }, captures);
    }

    static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) ids.append(0);
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }

    static BlueprintDecodePolicy policy() {
        return BlueprintDecodePolicy.permissive();
    }
}
