package club.heiqi.qz_architect.platform.forge.dev;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 每次重新打开磁盘文件；大范围统计按片让出，逐格输出保留有界摘要。 */
public final class CardInspectCommand extends CommandBase {

    private final ServerRuntime runtime;

    public CardInspectCommand(ServerRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public String getCommandName() {
        return "qz_card_dev";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/qz_card_dev inspect 蓝图UUID [x1 y1 z1 x2 y2 z2]";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (!club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled())
            throw new CommandException("请先在建筑师配置中开启 debug 探针");
        if ((args.length != 2 && args.length != 8) || !args[0].equals("inspect"))
            throw new WrongUsageException(getCommandUsage(sender));
        UUID id;
        try {
            id = UUID.fromString(args[1]);
        } catch (IllegalArgumentException error) {
            throw new CommandException("非法蓝图 UUID");
        }
        runtime.inspect(
            runtime.library()
                .file(id),
            args,
            sender);
    }

    /** 创建不执行 I/O；调用方限制在途数量，并在同一文件工作者排尾推进与关闭。 */
    public static Inspection beginInspect(Path file, String[] args, BooleanSupplier active) {
        return new Inspection(file, args, active);
    }

    public static final class Inspection implements Closeable {

        private static final int CELLS_PER_STEP = 64, DETAILS = 16, DETAIL_CHARS = 256;
        private final Path file;
        private final String[] args;
        private final BooleanSupplier active;
        private final StringBuilder text = new StringBuilder();
        private PngCardReader card;
        private BodyReader body;
        private long minX, minY, minZ, maxX, maxY, maxZ, x, y, z, visited, entries, sources, total;
        private long pageX, pageY, pageZ, cellMinX, cellMinY, cellMinZ, cellMaxX, cellMaxY, cellMaxZ;
        private volatile boolean cancelled;
        private boolean ended;
        private String result;

        private Inspection(Path file, String[] args, BooleanSupplier active) {
            this.file = file;
            this.args = args.clone();
            this.active = java.util.Objects.requireNonNull(active);
        }

        public void cancel() {
            cancelled = true;
        }

        private boolean usable() {
            return !cancelled && active.getAsBoolean()
                && !Thread.currentThread()
                    .isInterrupted();
        }

        private void check() throws IOException {
            if (!usable()) throw new IOException("卡片检查已取消或会话已关闭");
        }

        /** 仅原文件工作者在片末读取，调用方可将此不可变文本交回宿主。 */
        public String progress() {
            return "卡片检查格位=" + visited + "/" + total;
        }

        private void open() throws IOException {
            if ((args.length != 2 && args.length != 8) || !args[0].equals("inspect")) throw new IOException("卡片检查参数无效");
            card = PngCardReader.openStreaming(file, this::usable);
            body = new BodyReader(card, 256, this::usable);
            minX = minY = minZ = 0;
            maxX = Math.min(7, body.sizeX() - 1);
            maxY = Math.min(7, body.sizeY() - 1);
            maxZ = Math.min(7, body.sizeZ() - 1);
            if (args.length == 8) try {
                minX = Long.parseLong(args[2]);
                minY = Long.parseLong(args[3]);
                minZ = Long.parseLong(args[4]);
                maxX = Long.parseLong(args[5]);
                maxY = Long.parseLong(args[6]);
                maxZ = Long.parseLong(args[7]);
            } catch (NumberFormatException error) {
                throw new IOException("非法查询坐标", error);
            }
            if (minX < 0 || minY < 0
                || minZ < 0
                || maxX < minX
                || maxY < minY
                || maxZ < minZ
                || maxX >= body.sizeX()
                || maxY >= body.sizeY()
                || maxZ >= body.sizeZ()) throw new IOException("查询范围越界");
            try {
                total = Math.multiplyExact(Math.multiplyExact(maxX - minX + 1, maxY - minY + 1), maxZ - minZ + 1);
            } catch (ArithmeticException error) {
                throw new IOException("查询格位数量超出可表示范围", error);
            }
            pageX = minX / BodyWriter.PAGE_SIZE;
            pageY = minY / BodyWriter.PAGE_SIZE;
            pageZ = minZ / BodyWriter.PAGE_SIZE;
            selectPage();
            text.append("蓝图 ")
                .append(card.identity())
                .append("，名称=");
            append(text, card.name(), text.length() + 256);
            text.append("，尺寸=")
                .append(body.sizeX())
                .append(',')
                .append(body.sizeY())
                .append(',')
                .append(body.sizeZ())
                .append("，记录=")
                .append(body.recordCount())
                .append("，页=")
                .append(body.pageCount());
        }

        /** 未完成返回 null；每片只消费固定上限格位，续片必须排回共享工作者队尾。 */
        public String advance(long deadline) throws IOException {
            if (ended) {
                if (result != null) return result;
                throw new IOException("卡片检查已关闭");
            }
            try {
                check();
                if (System.nanoTime() >= deadline) return null;
                if (body == null) open();
                int steps = 0;
                while (steps < CELLS_PER_STEP && System.nanoTime() < deadline) {
                    check();
                    body.readCells(x, y, z, x, y, z, this::accept);
                    steps++;
                    if (!nextCell()) return finish();
                }
                return null;
            } catch (IOException | RuntimeException error) {
                try {
                    close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        /** 访问顺序复用当前存储页，执行片长仍独立按格位与时间预算决定。 */
        private void selectPage() {
            long bx = pageX * BodyWriter.PAGE_SIZE, by = pageY * BodyWriter.PAGE_SIZE,
                bz = pageZ * BodyWriter.PAGE_SIZE;
            cellMinX = Math.max(minX, bx);
            cellMinY = Math.max(minY, by);
            cellMinZ = Math.max(minZ, bz);
            cellMaxX = bx + Math.min(BodyWriter.PAGE_SIZE - 1, maxX - bx);
            cellMaxY = by + Math.min(BodyWriter.PAGE_SIZE - 1, maxY - by);
            cellMaxZ = bz + Math.min(BodyWriter.PAGE_SIZE - 1, maxZ - bz);
            x = cellMinX;
            y = cellMinY;
            z = cellMinZ;
        }

        private boolean nextCell() {
            if (z < cellMaxZ) {
                z++;
                return true;
            }
            z = cellMinZ;
            if (y < cellMaxY) {
                y++;
                return true;
            }
            y = cellMinY;
            if (x < cellMaxX) {
                x++;
                return true;
            }
            if (pageZ < maxZ / BodyWriter.PAGE_SIZE) pageZ++;
            else {
                pageZ = minZ / BodyWriter.PAGE_SIZE;
                if (pageY < maxY / BodyWriter.PAGE_SIZE) pageY++;
                else {
                    pageY = minY / BodyWriter.PAGE_SIZE;
                    if (pageX < maxX / BodyWriter.PAGE_SIZE) pageX++;
                    else return false;
                }
            }
            selectPage();
            return true;
        }

        private void accept(long x, long y, long z, ContentRecord content) {
            visited = Math.incrementExact(visited);
            if (content.ref.partition.equals(ContentRecord.ENTRY)) entries = Math.incrementExact(entries);
            else sources = Math.incrementExact(sources);
            if (visited > DETAILS) return;
            StringBuilder row = new StringBuilder(DETAIL_CHARS);
            row.append("\n(")
                .append(x)
                .append(',')
                .append(y)
                .append(',')
                .append(z)
                .append(") ");
            append(row, content.ref.partition, Math.min(DETAIL_CHARS, row.length() + 64));
            row.append('#')
                .append(content.ref.id)
                .append(' ');
            append(row, content.contract, Math.min(DETAIL_CHARS, row.length() + 80));
            row.append(' ');
            describe(row, content.value, 0);
            text.append(row);
        }

        private static void describe(StringBuilder out, SemanticValue value, int depth) {
            if (out.length() >= DETAIL_CHARS) return;
            switch (value.type) {
                case TEXT:
                    append(out, value.text(), DETAIL_CHARS);
                    break;
                case BYTES:
                    append(out, value.toString(), DETAIL_CHARS);
                    break;
                case LIST:
                    append(
                        out,
                        "LIST[" + value.list()
                            .size() + "]",
                        DETAIL_CHARS);
                    break;
                case PROPERTIES:
                    append(out, "{", DETAIL_CHARS);
                    int count = 0;
                    for (Map.Entry<String, SemanticValue> field : value.propertyValues()
                        .entrySet()) {
                        if (count++ == 8 || out.length() >= DETAIL_CHARS) break;
                        append(out, field.getKey(), Math.min(DETAIL_CHARS, out.length() + 40));
                        append(out, "=", DETAIL_CHARS);
                        if (depth < 2) describe(out, field.getValue(), depth + 1);
                        else append(out, field.getValue().type.toString(), DETAIL_CHARS);
                        append(out, ";", DETAIL_CHARS);
                    }
                    append(out, "}", DETAIL_CHARS);
                    break;
                default:
                    append(out, value.toString(), DETAIL_CHARS);
            }
        }

        private static void append(StringBuilder out, String value, int limit) {
            int remaining = limit - out.length();
            if (remaining <= 0) return;
            if (value.length() <= remaining) out.append(value);
            else {
                out.append(value, 0, remaining - 1);
                out.append('…');
            }
        }

        private String finish() throws IOException {
            check();
            String value = text.append("\n查询格位=")
                .append(visited)
                .append("，正式=")
                .append(entries)
                .append("，来源=")
                .append(sources)
                .toString();
            close();
            result = value;
            return value;
        }

        @Override
        public void close() throws IOException {
            if (ended) return;
            ended = true;
            cancelled = true;
            text.setLength(0);
            try {
                if (body != null) body.close();
                else if (card != null) card.close();
            } finally {
                body = null;
                card = null;
            }
        }
    }
}
