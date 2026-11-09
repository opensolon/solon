package features;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.textstream.ServerSentEvent;
import org.noear.solon.net.http.textstream.TextStreamUtil;
import org.reactivestreams.Subscription;
import reactor.core.Disposable;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * 文本流读取：正常结束 / 读取出错 / 读取中取消 / 调度器拒绝时，响应都要被正确释放
 *
 * @since 4.2
 */
public class TextStreamReadTest {
    private Scheduler previous;

    @BeforeEach
    public void setup() {
        previous = TextStreamUtil.getScheduler();
    }

    @AfterEach
    public void teardown() {
        TextStreamUtil.setScheduler(previous);
    }

    @Test
    public void sse_complete_closesResponseOnce() throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(bytes("data: a\n\ndata: b\n\n"));

        List<String> data = TextStreamUtil.parseSseStream(fake.proxy())
                .map(ServerSentEvent::getData)
                .collectList()
                .block(Duration.ofSeconds(3));

        Assertions.assertEquals(Arrays.asList("a", "b"), data);
        // doFinally 在下游收到完成信号之后才执行：需要等一下再断言
        awaitTrue(() -> fake.closeCount.get() == 1, "response should be closed once");
        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort on complete");
    }

    @Test
    public void sse_done_stopsAndClosesResponse() throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(bytes("data: a\n\ndata: [DONE]\n\ndata: c\n\n"));

        List<String> data = TextStreamUtil.parseSseStream(fake.proxy())
                .map(ServerSentEvent::getData)
                .collectList()
                .block(Duration.ofSeconds(3));

        Assertions.assertEquals(Arrays.asList("a", "[DONE]"), data);
        awaitTrue(() -> fake.closeCount.get() == 1, "response should be closed once");
        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort on [DONE]");
    }

    @Test
    public void sse_readError_propagatesAndClosesResponse() throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(new FailingInputStream("data: a\n\n"));

        StepVerifier.create(TextStreamUtil.parseSseStream(fake.proxy()).map(ServerSentEvent::getData))
                .expectNext("a")
                .expectErrorMatches(e -> e instanceof IOException && "boom".equals(e.getMessage()))
                .verify(Duration.ofSeconds(3));

        awaitTrue(() -> fake.closeCount.get() == 1, "response should be closed once");
        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort on error");
    }

    @Test
    public void line_complete_closesResponseOnce() throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(bytes("l1\nl2\n"));

        List<String> lines = TextStreamUtil.parseLineStream(fake.proxy())
                .collectList()
                .block(Duration.ofSeconds(3));

        Assertions.assertEquals(Arrays.asList("l1", "l2"), lines);
        awaitTrue(() -> fake.closeCount.get() == 1, "response should be closed once");
        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort on complete");
    }

    @Test
    public void line_readError_propagatesAndClosesResponse() throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(new FailingInputStream("l1\n"));

        StepVerifier.create(TextStreamUtil.parseLineStream(fake.proxy()))
                .expectNext("l1")
                .expectErrorMatches(e -> e instanceof IOException && "boom".equals(e.getMessage()))
                .verify(Duration.ofSeconds(3));

        awaitTrue(() -> fake.closeCount.get() == 1, "response should be closed once");
        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort on error");
    }

    @Test
    public void lineInputStream_complete_closesStream() throws Exception {
        CountingInputStream body = new CountingInputStream("l1\nl2\n");

        List<String> lines = TextStreamUtil.parseLineStream(body)
                .collectList()
                .block(Duration.ofSeconds(3));

        Assertions.assertEquals(Arrays.asList("l1", "l2"), lines);
        awaitTrue(() -> body.closeCount.get() == 1, "stream should be closed once");
    }

    @Test
    public void sse_cancelWhileReading_readerThreadClosesStream() throws Exception {
        cancelWhileReading(true);
    }

    @Test
    public void line_cancelWhileReading_readerThreadClosesStream() throws Exception {
        cancelWhileReading(false);
    }

    /**
     * 读取阻塞中取消：取消方只中止；中止使读取抛错，错误不传给下游；读取线程退出时关闭流
     */
    private void cancelWhileReading(boolean sse) throws Exception {
        GateInputStream body = new GateInputStream();
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(body);
        fake.onAbort = body::abort;

        CountDownLatch first = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        Flux<?> flux = sse ? TextStreamUtil.parseSseStream(fake.proxy()) : TextStreamUtil.parseLineStream(fake.proxy());
        Disposable disposable = flux.subscribe(e -> first.countDown(), e -> errors.incrementAndGet());

        body.offer(sse ? "data: hello\n\n" : "hello\n");
        Assertions.assertTrue(first.await(3, TimeUnit.SECONDS), "should receive first item");
        Assertions.assertTrue(body.awaitBlocked(3000), "reader should block on next read");

        disposable.dispose();

        Assertions.assertEquals(1, fake.abortCount.get(), "should abort once");
        awaitTrue(() -> body.closeCount.get() == 1, "reader thread should close the stream");
        Assertions.assertEquals(0, fake.closeCount.get(), "canceller should not close response");
        Assertions.assertEquals(0, errors.get(), "error after cancel should not reach subscriber");
    }

    /**
     * 读取已结束（流已由读取线程关闭）、但下游还没收到完成信号时取消：不应再中止连接（避免关闭后再断开）
     */
    @Test
    public void cancelAfterReadFinished_doesNotAbort() throws Exception {
        CountingInputStream body = new CountingInputStream("l1\n");
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(body);

        // 不请求数据：读取线程把元素与完成信号都缓存起来，然后结束读取并关闭流
        BaseSubscriber<String> subscriber = new BaseSubscriber<String>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                //no request
            }
        };
        TextStreamUtil.parseLineStream(fake.proxy()).subscribe(subscriber);

        awaitTrue(() -> body.closeCount.get() == 1, "reader thread should close the stream");
        subscriber.dispose();

        Assertions.assertEquals(0, fake.abortCount.get(), "should not abort after read finished");
    }

    @Test
    public void schedulerRejected_errorsAndReleasesResponse() throws Exception {
        Scheduler disposed = Schedulers.newSingle("http-stream-disposed");
        disposed.dispose();
        TextStreamUtil.setScheduler(disposed);

        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(bytes("data: a\n\n"));

        StepVerifier.create(TextStreamUtil.parseSseStream(fake.proxy()))
                .expectError(RejectedExecutionException.class)
                .verify(Duration.ofSeconds(3));

        // 读取任务没提交成功：由取消保护中止并关闭（随后 doFinally 的 close 是重复关闭，无害）
        Assertions.assertEquals(1, fake.abortCount.get(), "should abort");
        Assertions.assertTrue(fake.closeCount.get() >= 1, "should close");
    }

    /// ///////////////

    static void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        Assertions.fail(message);
    }

    private static InputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 记录关闭次数的输入流
     */
    static class CountingInputStream extends ByteArrayInputStream {
        final AtomicInteger closeCount = new AtomicInteger();

        CountingInputStream(String text) {
            super(text.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() throws IOException {
            closeCount.incrementAndGet();
            super.close();
        }
    }

    /**
     * 先读出给定内容，之后读取抛出 IOException（模拟连接中途出错）
     */
    static class FailingInputStream extends InputStream {
        private final InputStream data;

        FailingInputStream(String text) {
            this.data = bytes(text);
        }

        @Override
        public int read() throws IOException {
            int b = data.read();
            if (b < 0) {
                throw new IOException("boom");
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = data.read(b, off, len);
            if (n < 0) {
                throw new IOException("boom");
            }
            return n;
        }
    }

    /**
     * 可控的阻塞输入流：没有数据时阻塞；abort 后阻塞中的读取抛出 IOException（模拟断开连接）
     */
    static class GateInputStream extends InputStream {
        private static final byte[] ABORT = new byte[0];
        private final LinkedBlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
        final AtomicInteger closeCount = new AtomicInteger();
        private volatile boolean blocked;
        private byte[] current;
        private int pos;

        void offer(String text) {
            chunks.offer(text.getBytes(StandardCharsets.UTF_8));
        }

        void abort() {
            chunks.offer(ABORT);
        }

        boolean awaitBlocked(long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (blocked) {
                    return true;
                }
                Thread.sleep(10);
            }
            return false;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (current == null || pos >= current.length) {
                try {
                    blocked = true;
                    current = chunks.take();
                    pos = 0;
                } catch (InterruptedException e) {
                    throw new IOException(e);
                } finally {
                    blocked = false;
                }
            }

            if (current == ABORT) {
                throw new IOException("aborted");
            }

            int n = Math.min(len, current.length - pos);
            System.arraycopy(current, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }
    }
}
