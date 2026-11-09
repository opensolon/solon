package features;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.textstream.TextStreamUtil;
import reactor.core.Disposable;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 文本流取消：读取任务开始前取消 / 读取中取消，都要释放响应
 *
 * @since 4.2
 */
public class TextStreamCancelTest {
    private Scheduler previous;
    private BlockedScheduler blocked;

    @BeforeEach
    public void setup() {
        previous = TextStreamUtil.getScheduler();
    }

    @AfterEach
    public void teardown() {
        TextStreamUtil.setScheduler(previous);
        if (blocked != null) {
            blocked.close();
            blocked = null;
        }
    }

    @Test
    public void sse_cancelBeforeRead_closesResponse() throws Exception {
        cancelBeforeRead(true);
    }

    @Test
    public void line_cancelBeforeRead_closesResponse() throws Exception {
        cancelBeforeRead(false);
    }

    private void cancelBeforeRead(boolean sse) throws Exception {
        blocked = new BlockedScheduler();
        TextStreamUtil.setScheduler(blocked.scheduler);

        ByteArrayInputStream body = new ByteArrayInputStream("data: hello\n\n".getBytes(StandardCharsets.UTF_8));
        FakeResponse fake = new FakeResponse(body);

        Disposable disposable = (sse ? TextStreamUtil.parseSseStream(fake.proxy()) : TextStreamUtil.parseLineStream(fake.proxy()))
                .subscribe();

        Assertions.assertTrue(blocked.awaitQueued(3000), "read task should be queued");
        disposable.dispose();

        // 读取任务还没执行：取消方负责关闭
        Assertions.assertEquals(1, fake.abortCount.get(), "should abort");
        Assertions.assertEquals(1, fake.closeCount.get(), "should close");

        // 放行调度器后，读取任务不应再读取已关闭的响应
        blocked.release();
        Thread.sleep(200);
        Assertions.assertEquals(13, body.available(), "body should not be read after cancel");
        Assertions.assertEquals(1, fake.closeCount.get());
    }

    @Test
    public void inputStream_cancelBeforeRead_closesStream() throws Exception {
        inputStreamCancelBeforeRead(true);
    }

    @Test
    public void lineInputStream_cancelBeforeRead_closesStream() throws Exception {
        inputStreamCancelBeforeRead(false);
    }

    private void inputStreamCancelBeforeRead(boolean sse) throws Exception {
        blocked = new BlockedScheduler();
        TextStreamUtil.setScheduler(blocked.scheduler);

        AtomicInteger closeCount = new AtomicInteger();
        InputStream body = new ByteArrayInputStream("data: hello\n\n".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closeCount.incrementAndGet();
                super.close();
            }
        };

        Disposable disposable = (sse ? TextStreamUtil.parseSseStream(body) : TextStreamUtil.parseLineStream(body)).subscribe();

        Assertions.assertTrue(blocked.awaitQueued(3000), "read task should be queued");
        disposable.dispose();

        Assertions.assertEquals(1, closeCount.get(), "stream should be closed");
    }

    @Test
    public void sse_cancelWhileReading_abortsWithoutClosing() throws Exception {
        PipedOutputStream writer = new PipedOutputStream();
        PipedInputStream body = new PipedInputStream(writer);
        FakeResponse fake = new FakeResponse(body);
        // 中止 = 断开连接：让阻塞中的读取失败退出
        fake.onAbort = () -> {
            try {
                writer.close();
            } catch (IOException ignored) {
                //ignore
            }
        };

        CountDownLatch firstEvent = new CountDownLatch(1);
        Disposable disposable = TextStreamUtil.parseSseStream(fake.proxy())
                .subscribe(e -> firstEvent.countDown());

        writer.write("data: hello\n\n".getBytes(StandardCharsets.UTF_8));
        writer.flush();
        Assertions.assertTrue(firstEvent.await(3, TimeUnit.SECONDS), "should receive first event");

        long t1 = System.currentTimeMillis();
        disposable.dispose();
        long t2 = System.currentTimeMillis();
        Assertions.assertTrue(t2 - t1 < 1000, "dispose should not block caller, took " + (t2 - t1) + "ms");

        // 读取中：取消方只中止，不关闭响应（避免与阻塞中的读取抢锁）
        Assertions.assertEquals(1, fake.abortCount.get(), "should abort once");
        Assertions.assertEquals(0, fake.closeCount.get(), "should not close from canceller");
    }

    /**
     * 唯一线程被占住的调度器：用于模拟"读取任务已提交、还没执行"
     */
    static class BlockedScheduler implements AutoCloseable {
        final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        final CountDownLatch released = new CountDownLatch(1);
        final Scheduler scheduler;

        BlockedScheduler() {
            executor.execute(() -> {
                try {
                    released.await();
                } catch (InterruptedException ignored) {
                    //ignore
                }
            });
            scheduler = Schedulers.fromExecutorService(executor);
        }

        boolean awaitQueued(long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (executor.getQueue().size() > 0) {
                    return true;
                }
                Thread.sleep(10);
            }
            return false;
        }

        void release() {
            released.countDown();
        }

        @Override
        public void close() {
            release();
            scheduler.dispose();
            executor.shutdownNow();
        }
    }

    /**
     * 记录 close / abort 调用的响应
     */
    static class FakeResponse implements InvocationHandler {
        final InputStream body;
        final AtomicInteger closeCount = new AtomicInteger();
        final AtomicInteger abortCount = new AtomicInteger();
        volatile Runnable onAbort;

        FakeResponse(InputStream body) {
            this.body = body;
        }

        HttpResponse proxy() {
            return (HttpResponse) Proxy.newProxyInstance(HttpResponse.class.getClassLoader(), new Class[]{HttpResponse.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "body":
                    return body;
                case "contentCharset":
                    return StandardCharsets.UTF_8;
                case "close":
                    closeCount.incrementAndGet();
                    body.close();
                    return null;
                case "abort":
                    abortCount.incrementAndGet();
                    if (onAbort != null) {
                        onAbort.run();
                    }
                    return null;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "FakeResponse";
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        }
    }
}
