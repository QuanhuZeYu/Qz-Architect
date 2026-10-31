package club.heiqi.qz_architect.core.collection;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/** 自然键序的不可变版本；只复制改变路径，未变子树与旧版本共享，键和值均不接收 null。 */
public final class PersistentMap<K extends Comparable<K>, V> extends AbstractMap<K, V> {

    private final Node<K, V> root;

    private PersistentMap(Node<K, V> root) {
        this.root = root;
    }

    public static <K extends Comparable<K>, V> PersistentMap<K, V> empty() {
        return new PersistentMap<>(null);
    }

    @Override
    public int size() {
        return size(root);
    }

    @Override
    public boolean containsKey(Object key) {
        return get(key) != null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public V get(Object key) {
        if (key == null) return null;
        try {
            return find(root, (K) key);
        } catch (ClassCastException incompatible) {
            return null;
        }
    }

    public PersistentMap<K, V> with(K key, V value) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        if (Objects.equals(find(root, key), value)) return this;
        return new PersistentMap<>(put(root, key, value));
    }

    public PersistentMap<K, V> without(K key) {
        Objects.requireNonNull(key);
        return find(root, key) == null ? this : new PersistentMap<>(remove(root, key));
    }

    /** 有序位置沿子树计数定位，供保持原顺序的不可变集合共用同一索引。 */
    public V valueAt(int index) {
        if (index < 0 || index >= size()) throw new IndexOutOfBoundsException("持久索引越界：" + index);
        Node<K, V> node = root;
        while (node != null) {
            int left = size(node.left);
            if (index < left) node = node.left;
            else if (index == left) return node.value;
            else {
                index -= left + 1;
                node = node.right;
            }
        }
        throw new IllegalStateException("持久索引计数损坏");
    }

    public int indexOfKey(K key) {
        Objects.requireNonNull(key);
        Node<K, V> node = root;
        int offset = 0;
        while (node != null) {
            int order = key.compareTo(node.key);
            if (order < 0) node = node.left;
            else if (order == 0) return offset + size(node.left);
            else {
                offset += size(node.left) + 1;
                node = node.right;
            }
        }
        return -1;
    }

    @Override
    public boolean equals(Object value) {
        if (value == this) return true;
        if (value instanceof PersistentMap) {
            PersistentMap<?, ?> other = (PersistentMap<?, ?>) value;
            if (size() != other.size()) return false;
            int equal = equalTree(root, other.root);
            if (equal >= 0) return equal == 1;
        }
        return super.equals(value);
    }

    /** 同形版本按共享子树跳过比较，避免 Signal 检查单键更新时再次遍历整图。 */
    private static int equalTree(Node<?, ?> first, Node<?, ?> second) {
        if (first == second) return 1;
        if (first == null || second == null) return 0;
        if (first.size != second.size) return 0;
        if (!Objects.equals(first.key, second.key)) return -1;
        if (!Objects.equals(first.value, second.value)) return 0;
        int left = equalTree(first.left, second.left);
        if (left == 0) return 0;
        int right = equalTree(first.right, second.right);
        if (right == 0) return 0;
        return left < 0 || right < 0 ? -1 : 1;
    }

    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return new AbstractSet<Map.Entry<K, V>>() {

            @Override
            public int size() {
                return PersistentMap.this.size();
            }

            @Override
            public boolean contains(Object value) {
                if (!(value instanceof Map.Entry)) return false;
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) value;
                V found = get(entry.getKey());
                return found != null && Objects.equals(found, entry.getValue());
            }

            @Override
            public Iterator<Map.Entry<K, V>> iterator() {
                return new Iterator<Map.Entry<K, V>>() {

                    private final ArrayDeque<Node<K, V>> pending = new ArrayDeque<>();
                    {
                        push(root);
                    }

                    private void push(Node<K, V> node) {
                        while (node != null) {
                            pending.addLast(node);
                            node = node.left;
                        }
                    }

                    @Override
                    public boolean hasNext() {
                        return !pending.isEmpty();
                    }

                    @Override
                    public Map.Entry<K, V> next() {
                        if (pending.isEmpty()) throw new NoSuchElementException();
                        Node<K, V> node = pending.removeLast();
                        push(node.right);
                        return new SimpleImmutableEntry<>(node.key, node.value);
                    }
                };
            }
        };
    }

    private static final class Node<K extends Comparable<K>, V> {

        final K key;
        final V value;
        final Node<K, V> left, right;
        final int height, size;

        Node(K key, V value, Node<K, V> left, Node<K, V> right) {
            this.key = key;
            this.value = value;
            this.left = left;
            this.right = right;
            height = Math.max(height(left), height(right)) + 1;
            size = Math.addExact(Math.addExact(size(left), size(right)), 1);
        }
    }

    private static int size(Node<?, ?> node) {
        return node == null ? 0 : node.size;
    }

    private static int height(Node<?, ?> node) {
        return node == null ? 0 : node.height;
    }

    private static <K extends Comparable<K>, V> V find(Node<K, V> node, K key) {
        while (node != null) {
            int order = key.compareTo(node.key);
            if (order == 0) return node.value;
            node = order < 0 ? node.left : node.right;
        }
        return null;
    }

    private static <K extends Comparable<K>, V> Node<K, V> put(Node<K, V> node, K key, V value) {
        if (node == null) return new Node<>(key, value, null, null);
        int order = key.compareTo(node.key);
        if (order == 0) return new Node<>(node.key, value, node.left, node.right);
        return balance(
            order < 0 ? new Node<>(node.key, node.value, put(node.left, key, value), node.right)
                : new Node<>(node.key, node.value, node.left, put(node.right, key, value)));
    }

    private static <K extends Comparable<K>, V> Node<K, V> remove(Node<K, V> node, K key) {
        if (node == null) throw new IllegalStateException("持久索引缺少键");
        int order = key.compareTo(node.key);
        if (order < 0) return balance(new Node<>(node.key, node.value, remove(node.left, key), node.right));
        if (order > 0) return balance(new Node<>(node.key, node.value, node.left, remove(node.right, key)));
        if (node.left == null) return node.right;
        if (node.right == null) return node.left;
        Node<K, V> following = node.right;
        while (following.left != null) following = following.left;
        return balance(new Node<>(following.key, following.value, node.left, remove(node.right, following.key)));
    }

    private static <K extends Comparable<K>, V> Node<K, V> balance(Node<K, V> node) {
        int difference = height(node.left) - height(node.right);
        if (difference > 1) {
            Node<K, V> left = node.left;
            if (height(left.left) < height(left.right)) left = left(left);
            return right(new Node<>(node.key, node.value, left, node.right));
        }
        if (difference < -1) {
            Node<K, V> right = node.right;
            if (height(right.right) < height(right.left)) right = right(right);
            return left(new Node<>(node.key, node.value, node.left, right));
        }
        return node;
    }

    private static <K extends Comparable<K>, V> Node<K, V> left(Node<K, V> root) {
        Node<K, V> pivot = root.right;
        return new Node<>(pivot.key, pivot.value, new Node<>(root.key, root.value, root.left, pivot.left), pivot.right);
    }

    private static <K extends Comparable<K>, V> Node<K, V> right(Node<K, V> root) {
        Node<K, V> pivot = root.left;
        return new Node<>(
            pivot.key,
            pivot.value,
            pivot.left,
            new Node<>(root.key, root.value, pivot.right, root.right));
    }
}
