package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/** A case-sensitive, ASCII content identifier in {@code namespace:path} form. */
public final class ContentId implements Comparable<ContentId> {

    private final String namespace;
    private final String path;
    private final String serialized;

    public ContentId(String namespace, String path) {
        this.namespace = requireSegment(namespace, false, "namespace");
        this.path = requireSegment(path, true, "path");
        this.serialized = namespace + ':' + path;
    }

    public static ContentId parse(String value) {
        Objects.requireNonNull(value, "value");
        int separator = value.indexOf(':');
        if (separator <= 0 || separator != value.lastIndexOf(':') || separator == value.length() - 1) {
            throw new IllegalArgumentException("ContentId must contain exactly one separator between non-empty segments");
        }
        return new ContentId(value.substring(0, separator), value.substring(separator + 1));
    }

    public String getNamespace() {
        return namespace;
    }

    public String getPath() {
        return path;
    }

    @Override
    public int compareTo(ContentId other) {
        Objects.requireNonNull(other, "other");
        // Every accepted character is ASCII, so String order is ASCII byte lexicographic order.
        return serialized.compareTo(other.serialized);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ContentId)) {
            return false;
        }
        ContentId that = (ContentId) other;
        return namespace.equals(that.namespace) && path.equals(that.path);
    }

    @Override
    public int hashCode() {
        return 31 * namespace.hashCode() + path.hashCode();
    }

    @Override
    public String toString() {
        return serialized;
    }

    private static String requireSegment(String value, boolean pathSegment, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            boolean accepted = character >= 'A' && character <= 'Z'
                || character >= 'a' && character <= 'z'
                || character >= '0' && character <= '9'
                || character == '_'
                || character == '.'
                || character == '-'
                // 注册身份必须原样保留：旧版模组使用 BuildCraft|Core、Typesetting Machine、Wood'sGlass 等名称。
                // 这些是内容身份而非文件路径，不做改名、trim 或跳过；仍拒绝分隔符、控制字符和非 ASCII。
                || character == '|'
                || pathSegment && (character == '/' || character == ' ' || character == '\'');
            if (!accepted) {
                throw new IllegalArgumentException(name + " contains a non-canonical character at index " + index);
            }
        }
        return value;
    }
}
