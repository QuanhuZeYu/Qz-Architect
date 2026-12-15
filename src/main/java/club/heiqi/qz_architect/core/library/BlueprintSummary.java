package club.heiqi.qz_architect.core.library;

import java.util.UUID;

/** 蓝图库条目的业务摘要；具体文件格式在存储边界生成这些事实。 */
public final class BlueprintSummary {

    public final BlueprintIdentity identity;
    public final UUID owner;
    public final String name, world;
    public final BlueprintKind kind;
    public final long bodyLength, sizeX, sizeY, sizeZ;
    public final BlueprintMarks marks;

    public BlueprintSummary(BlueprintIdentity identity, UUID owner, String name, String world, long bodyLength,
        long sizeX, long sizeY, long sizeZ) {
        this(identity, owner, name, world, bodyLength, sizeX, sizeY, sizeZ, BlueprintMarks.EMPTY);
    }

    public BlueprintSummary(BlueprintIdentity identity, UUID owner, String name, String world, long bodyLength,
        long sizeX, long sizeY, long sizeZ, BlueprintMarks marks) {
        this.identity = identity;
        this.owner = owner;
        this.name = name;
        this.world = world;
        this.kind = BlueprintKind.fromWorld(world);
        this.bodyLength = bodyLength;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.marks = marks;
    }

    public boolean editable() {
        return BlueprintKind.editable(world);
    }
}
