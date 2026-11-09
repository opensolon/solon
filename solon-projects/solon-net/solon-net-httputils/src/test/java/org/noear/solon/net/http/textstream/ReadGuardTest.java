package org.noear.solon.net.http.textstream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 读取线程与取消方之间的状态协调
 *
 * @since 4.2
 */
public class ReadGuardTest {
    private final AtomicInteger aborts = new AtomicInteger();
    private final AtomicInteger closes = new AtomicInteger();
    private final TextStreamUtil.ReadGuard guard = new TextStreamUtil.ReadGuard(aborts::incrementAndGet, closes::incrementAndGet);

    @Test
    public void cancelBeforeStart_closesOnceAndBlocksStart() {
        guard.cancel();
        guard.cancel();

        Assertions.assertEquals(1, closes.get());
        Assertions.assertEquals(0, aborts.get());
        Assertions.assertFalse(guard.tryStart(), "read should not start after cancel");
    }

    @Test
    public void cancelWhileReading_abortsOnce() {
        Assertions.assertTrue(guard.tryStart());
        guard.cancel();
        guard.cancel();
        guard.finish();

        Assertions.assertEquals(1, aborts.get());
        Assertions.assertEquals(0, closes.get());
    }

    @Test
    public void cancelAfterFinish_doesNothing() {
        Assertions.assertTrue(guard.tryStart());
        guard.finish();
        guard.cancel();

        Assertions.assertEquals(0, aborts.get());
        Assertions.assertEquals(0, closes.get());
    }
}
