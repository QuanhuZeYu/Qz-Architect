package club.heiqi.qz_architect.blueprint.adapter;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

/** 显式来源语义迁移；只有 UNCLAIMED 能把内容交给下一个候选。 */
@FunctionalInterface
public interface ContentMigration {
    ConversionResult<BlueprintContent> migrate(BlueprintContent source, SourceManifest origin,
        EnvironmentManifest target) throws IOException;

    static ConversionResult<BlueprintContent> firstClaimed(BlueprintContent source, SourceManifest origin,
        EnvironmentManifest target, List<? extends ContentMigration> candidates) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(candidates, "candidates");
        for (ContentMigration candidate : candidates) {
            ConversionResult<BlueprintContent> result = Objects.requireNonNull(candidate, "candidate")
                .migrate(source, origin, target);
            if (result.kind() != ConversionResult.Kind.UNCLAIMED) return result;
        }
        return ConversionResult.unclaimed();
    }

    static boolean isExecutable(ConversionResult<?> result, boolean allowLossy) {
        Objects.requireNonNull(result, "result");
        return result.kind() == ConversionResult.Kind.SUPPORTED
            || (allowLossy && result.kind() == ConversionResult.Kind.LOSSY);
    }
}
