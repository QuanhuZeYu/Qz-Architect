package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.zip.CRC32;

/** 每个非空身份一份小记录。路径用于直达，内容再核归属；扫描只复用相同文件版本。 */
final class BlueprintMarkStore {

    private static final int LIMIT = 4096;
    private final Path directory;

    BlueprintMarkStore(Path library) {
        directory = library.resolve("marks");
    }

    static final class Record {

        static final Record EMPTY = new Record(BlueprintMarks.EMPTY, null);
        final BlueprintMarks marks;
        final BasicFileAttributes stamp;

        Record(BlueprintMarks marks, BasicFileAttributes stamp) {
            this.marks = marks;
            this.stamp = stamp;
        }
    }

    private Path file(BlueprintIdentity content) {
        return directory.resolve(content.toString().replace('/', '-') + ".marks");
    }

    boolean absent() {
        try {
            return Files.notExists(directory, LinkOption.NOFOLLOW_LINKS);
        } catch (SecurityException ignored) {
            // 无权读取不等于不存在，逐卡读取时反馈实际错误。
            return false;
        }
    }

    Record load(BlueprintIdentity content, Record cached) {
        try {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                if (absent()) return Record.EMPTY;
                throw new IOException("本地标记目录不可用");
            }
            Path file = file(content);
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return Record.EMPTY;
            BasicFileAttributes stamp = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!stamp.isRegularFile() || stamp.size() <= Integer.BYTES || stamp.size() > LIMIT)
                throw new IOException("标记文件类型或长度错误");
            if (cached != null && BlueprintIndex.sameVersion(cached.stamp, stamp)) return cached;

            ByteBuffer bytes = ByteBuffer.allocate((int) stamp.size());
            try (SeekableByteChannel in = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                while (bytes.hasRemaining()) {
                    if (in.read(bytes) <= 0) throw new IOException("标记记录不完整");
                }
                if (in.size() != stamp.size()) throw new IOException("读取期间标记文件已变化");
            }
            bytes.flip();
            int expected = bytes.getInt();
            CRC32 crc = new CRC32();
            crc.update(bytes.duplicate());
            if (expected != (int) crc.getValue()) throw new IOException("标记校验失败");
            String[] fields = StandardCharsets.UTF_8.newDecoder().decode(bytes).toString().split("\n", -1);
            if (fields.length != 3 || !fields[0].equals(content.toString())) throw new IOException("标记归属或格式错误");
            if (!fields[1].equals("1") && !fields[1].equals("0")) throw new IOException("收藏状态错误");
            BlueprintMarks marks = BlueprintMarks.of(fields[1].equals("1"), fields[2]);
            if (marks.equals(BlueprintMarks.EMPTY) || !marks.text().equals(fields[2])) throw new IOException("标签格式错误");
            return new Record(marks, stamp);
        } catch (IOException | IllegalArgumentException | SecurityException | UnsupportedOperationException error) {
            return new Record(BlueprintMarks.unavailable("无法读取本地标记：" + error.getMessage()), null);
        }
    }

    private void requireDirectory() throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("本地标记目录不可用");
    }

    /** 暂存归后台调用者持有；发布权被撤销、校验失败或写入中断时由同一作用域清理。 */
    final class Update implements Closeable {

        private final BlueprintIdentity content;
        private final Record before;
        private final BlueprintMarks replacement;
        private Path staged;
        private boolean finished;

        Update(BlueprintIdentity content, Record before, BlueprintMarks replacement) {
            this.content = content;
            this.before = before;
            this.replacement = replacement;
        }

        void stage() throws IOException {
            if (replacement.equals(before.marks) || replacement.equals(BlueprintMarks.EMPTY)) return;
            String text = content + (replacement.favorite ? "\n1\n" : "\n0\n") + replacement.text();
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);
            if (payload.length > LIMIT - Integer.BYTES) throw new IOException("标记记录过长");
            CRC32 crc = new CRC32();
            crc.update(payload);
            ByteBuffer bytes = ByteBuffer.allocate(Integer.BYTES + payload.length);
            bytes.putInt((int) crc.getValue()).put(payload);
            Files.createDirectories(directory);
            requireDirectory();
            staged = Files.createTempFile(directory, ".marks-", ".tmp");
            Files.write(staged, bytes.array(), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        }

        void publish() throws IOException {
            if (finished) throw new IOException("本地标记更新已结束");
            if (!replacement.equals(before.marks)) {
                Path target = requireUnchanged(content, before);
                if (replacement.equals(BlueprintMarks.EMPTY)) Files.delete(target);
                else Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                staged = null;
            }
            finished = true;
        }

        void requirePublished() throws IOException {
            if (!finished) throw new IOException("本地标记未发布");
        }

        @Override
        public void close() throws IOException {
            finished = true;
            if (staged != null) Files.deleteIfExists(staged);
        }
    }

    private Path requireUnchanged(BlueprintIdentity content, Record before) throws IOException {
        requireDirectory();
        Path target = file(content);
        boolean unchanged = before.stamp == null ? Files.notExists(target, LinkOption.NOFOLLOW_LINKS)
            : BlueprintIndex.sameVersion(before.stamp, Files.readAttributes(target, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS));
        if (!unchanged) throw new IOException("本地标记已变化，请刷新列表");
        return target;
    }

    String remove(BlueprintIdentity content) {
        try {
            Record record = load(content, null);
            if (!record.marks.problem.isEmpty()) throw new IOException(record.marks.problem);
            if (record != Record.EMPTY) Files.delete(requireUnchanged(content, record));
            return "";
        } catch (IOException | SecurityException | UnsupportedOperationException error) {
            return "蓝图已删除，未能清理本地标记 " + content + "：" + error.getMessage();
        }
    }
}
