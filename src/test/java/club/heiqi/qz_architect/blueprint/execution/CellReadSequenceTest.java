package club.heiqi.qz_architect.blueprint.execution;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/**
 * 有界预取序列（§6.6 重排窗口）的行为防线：乱序到达按序提交、窗口满停止预取、失败按位提交
 * 不越位、取消后停止补发与提交。断言都是行为（提交序、窗口计数、回调次数），不写字面快照。
 */
public class CellReadSequenceTest {

    @Test
    public void outOfOrderArrivalsSubmitStrictlyInOrder() {
        OwnerMailbox mailbox = new OwnerMailbox();
        FakePort port = new FakePort(mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        List<Long> seenIndexes = new ArrayList<Long>();
        CubicCell[] values = cells(5);
        CellReadSequence sequence = CellReadSequence.start(port, 5L, 3,
            (index, result) -> {
                seenIndexes.add(index);
                seen.add(result);
            });

        assertEquals("启动即预发一个窗口", 3, port.issued.size());
        port.succeed(2L, values[2]);
        mailbox.drain(16);
        assertEquals("期望序号 0 未到，2 不得越位提交", 0, seen.size());
        port.succeed(0L, values[0]);
        mailbox.drain(16);
        assertEquals(1, seen.size());
        assertSame(values[0], seen.get(0).value());
        port.succeed(1L, values[1]);
        mailbox.drain(16);
        assertEquals("0/1/2 到齐后必须连续按序提交", 3, seen.size());
        assertSame(values[1], seen.get(1).value());
        assertSame(values[2], seen.get(2).value());
        port.succeed(4L, values[4]);
        port.succeed(3L, values[3]);
        mailbox.drain(16);
        assertEquals(5, seen.size());
        for (int index = 0; index < 5; index++) {
            assertEquals("第 " + index + " 个提交必须携带序号 " + index,
                index, seenIndexes.get(index).intValue());
            assertSame("第 " + index + " 个提交必须是序号 " + index, values[index], seen.get(index).value());
            assertTrue(sequence.outstanding() <= 3L);
        }
        assertTrue(sequence.isDone());
        assertEquals(5L, sequence.nextExpected());
    }

    @Test
    public void aFullWindowStopsPrefetchUntilTheConsumerTakesOne() {
        OwnerMailbox mailbox = new OwnerMailbox();
        FakePort port = new FakePort(mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        CubicCell[] values = cells(6);
        CellReadSequence sequence = CellReadSequence.start(port, 6L, 2, (index, result) -> seen.add(result));

        assertEquals("窗口 2：启动只发 2 个", 2, port.issued.size());
        assertEquals(2L, sequence.outstanding());
        port.succeed(1L, values[1]);
        mailbox.drain(16);
        assertEquals("0 未到，窗口不得因乱序回执而扩张", 2, port.issued.size());
        assertEquals("窗口满时停止预取", 2L, sequence.outstanding());
        port.succeed(0L, values[0]);
        mailbox.drain(16);
        assertEquals("消费方取走 0/1 两个，恰好补发两个", 4, port.issued.size());
        assertEquals("补发只填回空位，窗口上界不扩张", 2L, sequence.outstanding());
        assertEquals("补发的必须是下一个未发序号", 2L, port.issued.get(2).longValue());
        assertEquals(3L, port.issued.get(3).longValue());
        assertEquals(2, seen.size());
    }

    @Test
    public void failuresSubmitAtTheirPositionWithoutJumpingTheQueue() {
        OwnerMailbox mailbox = new OwnerMailbox();
        FakePort port = new FakePort(mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        CubicCell[] values = cells(3);
        IOException broken = new IOException("injected read failure");
        CellReadSequence.start(port, 3L, 3, (index, result) -> seen.add(result));

        port.fail(1L, broken);
        mailbox.drain(16);
        assertEquals("失败也不得越位提交", 0, seen.size());
        port.succeed(0L, values[0]);
        mailbox.drain(16);
        assertEquals(2, seen.size());
        assertSame(ReadResult.Kind.SUCCEEDED, seen.get(0).kind());
        assertSame(ReadResult.Kind.FAILED, seen.get(1).kind());
        assertSame(broken, seen.get(1).failure());
        port.succeed(2L, values[2]);
        mailbox.drain(16);
        assertEquals("单格失败不吞掉后续格的交付", 3, seen.size());
        assertSame(values[2], seen.get(2).value());
    }

    @Test
    public void cancelStopsSubmissionAndFurtherIssues() {
        OwnerMailbox mailbox = new OwnerMailbox();
        FakePort port = new FakePort(mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        CubicCell[] values = cells(4);
        CellReadSequence sequence = CellReadSequence.start(port, 4L, 2, (index, result) -> seen.add(result));

        sequence.cancel();
        sequence.cancel();
        port.succeed(0L, values[0]);
        mailbox.drain(16);
        assertEquals("取消后未提交的值不再交付", 0, seen.size());
        assertEquals("取消后不再补发", 2, port.issued.size());
        assertFalse(sequence.isDone());
    }

    @Test
    public void anEmptySequenceCompletesWithoutAnyCallback() {
        OwnerMailbox mailbox = new OwnerMailbox();
        FakePort port = new FakePort(mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        CellReadSequence sequence = CellReadSequence.start(port, 0L, 4, (index, result) -> seen.add(result));

        assertTrue(sequence.isDone());
        assertTrue(port.issued.isEmpty());
        assertTrue(seen.isEmpty());
    }

    /** 可控完成顺序的假端口：完成走真实 {@link ReadTicket}＋owner 邮箱，与生产交付语义一致。 */
    private static final class FakePort implements CellReadPort {

        final OwnerMailbox mailbox;
        final List<Long> issued = new ArrayList<Long>();
        private final Map<Long, ReadTicket<CubicCell>> tickets = new LinkedHashMap<Long, ReadTicket<CubicCell>>();

        FakePort(OwnerMailbox mailbox) {
            this.mailbox = mailbox;
        }

        @Override
        public PendingRead request(long cellIndex, ReadCompletion<CubicCell> completion) {
            issued.add(cellIndex);
            ReadTicket<CubicCell> ticket = new ReadTicket<CubicCell>(mailbox, completion);
            tickets.put(cellIndex, ticket);
            return ticket;
        }

        void succeed(long cellIndex, CubicCell value) {
            tickets.get(cellIndex).succeed(value);
        }

        void fail(long cellIndex, Throwable failure) {
            tickets.get(cellIndex).fail(failure);
        }
    }

    /** 每个序号一个可辨认的 cell：palette 内容身份按序号区分（规范首引序、非空状态必被引用）。 */
    private static CubicCell[] cells(int count) {
        CubicCell[] values = new CubicCell[count];
        for (int index = 0; index < count; index++) {
            BlueprintState content = BlueprintState.content(
                new SchemaRef(ContentId.parse("test:sequence"), 0),
                ContentId.parse("test:cell_" + index),
                new ContentId[0],
                new StateValue[0]);
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            ids.append(1);
            for (int local = 1; local < CubicCell.VOLUME; local++) {
                ids.append(0);
            }
            values[index] = new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), content }, ids.freeze());
        }
        return values;
    }
}
