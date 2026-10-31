package club.heiqi.qz_architect.core.content;

/** 组成的语义引用与局部位置；宿主对象和来源字节不参与成员身份。 */
public final class ContentComponent {

    public final RecordRef ref;
    public final long x, y, z;
    public final String role;

    public ContentComponent(RecordRef ref, long x, long y, long z, String role) {
        this.ref = java.util.Objects.requireNonNull(ref);
        this.x = x;
        this.y = y;
        this.z = z;
        this.role = role == null ? "" : role;
    }
}
