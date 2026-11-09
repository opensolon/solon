package features;

import okhttp3.Call;
import okhttp3.Response;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.impl.jdk.JdkHttpDispatcherLoader;
import org.noear.solon.net.http.impl.jdk.JdkHttpUtils;
import org.noear.solon.net.http.impl.okhttp.OkHttpUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 异步请求回调分支：请求出错、future 先被取消、调度器拒绝
 *
 * @since 4.2
 */
public class AsyncCallbackTest {
    private static final String UNUSED_URL = "http://127.0.0.1:1/x";

    /// ////////////// JDK

    @Test
    public void jdk_requestThrows_completesExceptionally() throws Exception {
        StubJdkHttpUtils http = new StubJdkHttpUtils(future -> {
            throw new IllegalStateException("boom");
        });

        assertFailedWith(http.execAsync("GET"), IllegalStateException.class);
    }

    @Test
    public void jdk_cancelledWhileRequesting_closesResponse() throws Exception {
        cancelledWhileRequesting(false);
    }

    @Test
    public void jdk_cancelledWhileRequesting_closeFailureIgnored() throws Exception {
        cancelledWhileRequesting(true);
    }

    private void cancelledWhileRequesting(boolean closeFails) throws Exception {
        TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(body(closeFails));
        CountDownLatch cancelled = new CountDownLatch(1);

        StubJdkHttpUtils http = new StubJdkHttpUtils(future -> {
            // 请求进行中被取消：请求返回的响应没人接收
            await(cancelled);
            return fake.proxy();
        });

        CompletableFuture<HttpResponse> future = http.execAsync("GET");
        Assertions.assertTrue(http.requested.await(3, TimeUnit.SECONDS));
        future.cancel(true);
        cancelled.countDown();

        TextStreamReadTest.awaitTrue(() -> fake.closeCount.get() == 1, "orphan response should be closed");
    }

    @Test
    public void jdk_cancelledBeforeDispatch_skipsRequest() throws Exception {
        ExecutorService blocked = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        blocked.execute(() -> await(release));

        StubJdkHttpUtils http = new StubJdkHttpUtils(future -> null);

        withDispatcher(blocked, () -> {
            CompletableFuture<HttpResponse> future = http.execAsync("GET");
            future.cancel(true);
            release.countDown();
        });

        blocked.shutdown();
        Assertions.assertTrue(blocked.awaitTermination(3, TimeUnit.SECONDS));
        Assertions.assertEquals(1, http.requested.getCount(), "request should not be sent after cancel");
    }

    @Test
    public void jdk_dispatcherRejected_completesExceptionally() throws Exception {
        ExecutorService shutdown = Executors.newSingleThreadExecutor();
        shutdown.shutdown();

        StubJdkHttpUtils http = new StubJdkHttpUtils(future -> null);

        withDispatcher(shutdown, () -> {
            assertFailedWith(http.execAsync("GET"), RejectedExecutionException.class);
        });
    }

    /// ////////////// OkHttp

    @Test
    public void ok_getResponseThrows_completesExceptionally() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            StubOkHttpUtils http = new StubOkHttpUtils(server.url("/ok"), future -> {
                throw new IOException("boom");
            });

            assertFailedWith(http.execAsync("GET"), IOException.class);
        }
    }

    @Test
    public void ok_cancelledWhileResponding_closesResponse() throws Exception {
        okCancelledWhileResponding(false);
    }

    @Test
    public void ok_cancelledWhileResponding_closeFailureIgnored() throws Exception {
        okCancelledWhileResponding(true);
    }

    private void okCancelledWhileResponding(boolean closeFails) throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            TextStreamCancelTest.FakeResponse fake = new TextStreamCancelTest.FakeResponse(body(closeFails));
            CountDownLatch cancelled = new CountDownLatch(1);

            StubOkHttpUtils http = new StubOkHttpUtils(server.url("/ok"), future -> {
                await(cancelled);
                return fake.proxy();
            });

            CompletableFuture<HttpResponse> future = http.execAsync("GET");
            Assertions.assertTrue(http.responded.await(3, TimeUnit.SECONDS));
            future.cancel(true);
            cancelled.countDown();

            TextStreamReadTest.awaitTrue(() -> fake.closeCount.get() == 1, "orphan response should be closed");
        }
    }

    /// //////////////

    private static InputStream body(boolean closeFails) {
        return new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws IOException {
                if (closeFails) {
                    throw new IOException("close failed");
                }
            }
        };
    }

    private static void assertFailedWith(CompletableFuture<HttpResponse> future, Class<? extends Throwable> type) throws Exception {
        try {
            future.get(3, TimeUnit.SECONDS);
            Assertions.fail("should fail");
        } catch (ExecutionException e) {
            Assertions.assertTrue(type.isInstance(e.getCause()), "unexpected: " + e.getCause());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            //ignore
        }
    }

    /**
     * 临时替换 JDK 实现的全局调度线程池
     */
    private static void withDispatcher(ExecutorService executor, ThrowingRunnable task) throws Exception {
        Field loaderField = JdkHttpUtils.class.getDeclaredField("dispatcherLoader");
        loaderField.setAccessible(true);
        JdkHttpDispatcherLoader loader = (JdkHttpDispatcherLoader) loaderField.get(null);

        Field field = JdkHttpDispatcherLoader.class.getDeclaredField("dispatcher");
        field.setAccessible(true);
        Object previous = field.get(loader);
        field.set(loader, executor);
        try {
            task.run();
        } finally {
            field.set(loader, previous);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    interface ResponseHandler {
        HttpResponse handle(CompletableFuture<HttpResponse> future) throws IOException;
    }

    /**
     * 不发真实请求的 JDK 实现
     */
    static class StubJdkHttpUtils extends JdkHttpUtils {
        final CountDownLatch requested = new CountDownLatch(1);
        final ResponseHandler handler;

        StubJdkHttpUtils(ResponseHandler handler) {
            super(UNUSED_URL);
            this.handler = handler;
        }

        @Override
        protected HttpResponse request(HttpURLConnection _builder, String method, CompletableFuture<HttpResponse> future) throws IOException {
            requested.countDown();
            return handler.handle(future);
        }
    }

    /**
     * 收到真实响应后交给 handler 处理的 OkHttp 实现
     */
    static class StubOkHttpUtils extends OkHttpUtils {
        final CountDownLatch responded = new CountDownLatch(1);
        final ResponseHandler handler;

        StubOkHttpUtils(String url, ResponseHandler handler) {
            super(url);
            this.handler = handler;
        }

        @Override
        protected HttpResponse getResponse(Call call, Response response, String method, CompletableFuture<HttpResponse> future) throws IOException {
            response.close();
            responded.countDown();
            return handler.handle(future);
        }
    }
}
