package club.heiqi.qz_architect.blueprint.library;

import static org.junit.Assert.*;

import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/** 真实跨线程文件发布，防止工作器修改 owner 索引或迟到回执覆盖新的可见性。 */
public class BlueprintLibraryPublicationTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void ioPublicationSurvivesMissingReceiptWithoutTouchingOwnerIndex() throws Exception {
        Path root = temporary.newFolder("library").toPath();
        Path staging = temporary.newFolder("staging").toPath();
        BlueprintLibrary library = BlueprintLibrary.open(root);
        BlueprintMetadata metadata = new BlueprintMetadata("publication", "发布", "owner", "创建者", 1L,
            Visibility.PRIVATE, new BlueprintMetadata.Bounds(0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        BlueprintLibrary.PreparedStore prepared = library.prepareStore(metadata);
        BlueprintLibrary.StoreReceipt receipt;
        byte[] frame;
        try (ShardStore shards = ShardStore.create(staging, ShardPlan.of(1L, 1), new byte[] {1, 2})) {
            shards.appendCell(0L, new byte[] {3, 4, 5});
            shards.complete();
            frame = shards.readShardFrame(0);
            FutureTask<BlueprintLibrary.StoreReceipt> task = new FutureTask<>(() -> {
                BlueprintLibrary.StoreReceipt completed = prepared.publish(shards);
                try {
                    library.acceptStore(completed);
                    fail("IO 线程不能提交 owner 索引");
                } catch (IllegalStateException expected) { }
                return completed;
            });
            Thread worker = new Thread(task, "publication-test");
            worker.setDaemon(true);
            worker.start();
            receipt = task.get(10L, TimeUnit.SECONDS);
            assertEquals("文件发布不隐式修改内存索引", 0, library.size());
            try {
                prepared.publish(shards);
                fail("同一发布操作不能重放文件效果");
            } catch (IllegalStateException expected) { }
        }
        BlueprintAccess.Viewer owner = new BlueprintAccess.Viewer("owner", false, false);
        BlueprintLibrary recovered = BlueprintLibrary.open(root);
        assertArrayEquals("未接回执且临时存储已关闭，已发布档案仍可恢复", frame,
            recovered.readShardFrame("publication", 0, owner));
        try {
            recovered.acceptStore(receipt);
            fail("新库实例不能接纳旧实例回执");
        } catch (IllegalArgumentException expected) { }
        assertSame(receipt.entry(), library.acceptStore(receipt));
        library.setVisibility("publication", Visibility.PUBLIC, owner);
        assertEquals("重复回执不得恢复旧的私有元数据", Visibility.PUBLIC,
            library.acceptStore(receipt).metadata().visibility());
        assertArrayEquals(frame, library.readShardFrame("publication", 0, owner));
    }
}
