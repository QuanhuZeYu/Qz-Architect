package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 验证索引读取在完整校验后按 cell 定位，且与线性结果一致。 */
public final class QzbpIndexReadTest {
    @Test
    public void 索引读取与完整读取产生相同的每格语义() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprint();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(original, output, SemanticBlueprintFixtures.policy());

        IndexedBlueprint indexed = new IndexedBlueprint(output.toByteArray(), SemanticBlueprintFixtures.policy());
        try {
            assertFalse(indexed.isReady());
            while (!indexed.isReady()) indexed.advance();
            assertEquals(original.getHeader(), indexed.getHeader());
            for (long index = 0; index < original.getHeader().getCellCount(); index++) {
                CubicCell expected = original.getCell(index);
                assertEquals(expected, indexed.getCell(index));
            }
            assertTrue(indexed.isReady());
        } finally {
            indexed.close();
        }
    }

    @Test
    public void 索引读取保留局部缺失与忽略原因() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprintWithCaptureGaps();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(original, output, SemanticBlueprintFixtures.policy());

        Blueprint complete = QzbpCodec.read(new ByteArrayInputStream(output.toByteArray()), SemanticBlueprintFixtures.policy());
        IndexedBlueprint indexed = new IndexedBlueprint(output.toByteArray(), SemanticBlueprintFixtures.policy());
        try {
            while (!indexed.isReady()) indexed.advance();
            CubicCell expected = complete.getCell(0);
            assertEquals(expected, indexed.getCell(0));
            assertEquals(expected.getCaptureCell(0), indexed.getCell(0).getCaptureCell(0));
            assertEquals(expected.getCaptureCell(2), indexed.getCell(0).getCaptureCell(2));
            assertEquals(expected.getCaptureCell(3), indexed.getCell(0).getCaptureCell(3));
        } finally {
            indexed.close();
        }
    }
}
