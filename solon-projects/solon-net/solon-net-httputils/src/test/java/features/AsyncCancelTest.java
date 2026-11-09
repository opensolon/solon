package features;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.HttpUtils;
import org.noear.solon.net.http.impl.jdk.JdkHttpDispatcherLoader;
import org.noear.solon.net.http.impl.jdk.JdkHttpUtils;
import org.noear.solon.net.http.impl.jdk.JdkHttpUtilsFactory;
import org.noear.solon.net.http.impl.okhttp.OkHttpUtilsFactory;
import org.noear.solon.net.http.textstream.ServerSentEvent;
import org.noear.solon.net.http.textstream.TextStreamUtil;
import reactor.core.Disposable;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayInputStream;
import java.time.Duration;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 异步请求取消联动：取消 future / 取消订阅后，底层连接应被断开
 *
 * @since 4.2
 */
public class AsyncCancelTest {
    private HoldServer server;

    @BeforeEach
    public void setup() throws Exception {
        server = new HoldServer();
    }

    @AfterEach
    public void teardown() {
        server.close();
    }

    @Test
    public void ok_cancelBeforeHeaders_closesConnection() throws Exception {
        cancelBeforeHeaders(OkHttpUtilsFactory.getInstance().http(server.url("/hang")));
    }

    @Test
    public void jdk_cancelBeforeHeaders_closesConnection() throws Exception {
        cancelBeforeHeaders(JdkHttpUtilsFactory.getInstance().http(server.url("/hang")));
    }

    private void cancelBeforeHeaders(HttpUtils http) throws Exception {
        server.mode = HoldServer.MODE_HANG;
        CompletableFuture<HttpResponse> future = http.execAsync("GET");

        Assertions.assertTrue(server.requestReceived.await(5, TimeUnit.SECONDS), "server should receive request");
        future.cancel(true);

        Assertions.assertTrue(server.clientClosed.await(5, TimeUnit.SECONDS), "connection should be closed after cancel");
    }

    @Test
    public void ok_sseDispose_closesConnection() throws Exception {
        sseDispose(OkHttpUtilsFactory.getInstance().http(server.url("/sse")));
    }

    @Test
    public void jdk_sseDispose_closesConnection() throws Exception {
        // JDK HttpURLConnection 无法打断阻塞读取：只要求 dispose 不阻塞调用方
        sseDispose(JdkHttpUtilsFactory.getInstance().http(server.url("/sse")), false);
    }

    private void sseDispose(HttpUtils http) throws Exception {
        sseDispose(http, true);
    }

    private void sseDispose(HttpUtils http, boolean expectPromptClose) throws Exception {
        server.mode = HoldServer.MODE_SSE_HOLD;
        CountDownLatch firstEvent = new CountDownLatch(1);
        AtomicReference<String> threadName = new AtomicReference<>();

        Disposable disposable = http.execAsSseStream("GET").subscribe((ServerSentEvent e) -> {
            threadName.set(Thread.currentThread().getName());
            firstEvent.countDown();
        });

        long t0 = System.currentTimeMillis();
        Assertions.assertTrue(firstEvent.await(3, TimeUnit.SECONDS), "should receive first event");
        long t1 = System.currentTimeMillis();
        disposable.dispose();
        long t2 = System.currentTimeMillis();
        Assertions.assertTrue(t2 - t1 < 1000, "dispose should not block caller, took " + (t2 - t1) + "ms");

        if (expectPromptClose) {
            Assertions.assertTrue(server.clientClosed.await(3, TimeUnit.SECONDS), "connection should be closed after dispose");
        }
        Assertions.assertTrue(threadName.get().startsWith("http-stream"), "stream should read on http-stream scheduler, but: " + threadName.get());
    }

    /**
     * JDK 取消后读取线程仍阻塞在 socket 上：该线程不能被当作空闲分给后续的流（否则后续流会排队等它读超时）
     */
    @Test
    public void jdk_sseDispose_doesNotBlockNextStream() throws Exception {
        Scheduler previous = TextStreamUtil.getScheduler();
        Scheduler fresh = Schedulers.newBoundedElastic(4, 100, "http-stream-test", 60, true);
        TextStreamUtil.setScheduler(fresh);
        try {
            sseDispose(JdkHttpUtilsFactory.getInstance().http(server.url("/sse")), false);

            String data = TextStreamUtil.parseSseStream(new ByteArrayInputStream("data: next\n\n".getBytes(StandardCharsets.UTF_8)))
                    .map(ServerSentEvent::getData)
                    .blockFirst(Duration.ofSeconds(2));
            Assertions.assertEquals("next", data);
        } finally {
            TextStreamUtil.setScheduler(previous);
            server.close();
            fresh.dispose();
        }
    }

    @Test
    public void ok_sseDisposeBeforeRead_closesConnection() throws Exception {
        sseDisposeBeforeRead(OkHttpUtilsFactory.getInstance().http(server.url("/sse")));
    }

    @Test
    public void jdk_sseDisposeBeforeRead_closesConnection() throws Exception {
        sseDisposeBeforeRead(JdkHttpUtilsFactory.getInstance().http(server.url("/sse")));
    }

    /**
     * 读取任务已提交到调度器、还没执行就取消：连接也必须被关闭
     */
    private void sseDisposeBeforeRead(HttpUtils http) throws Exception {
        server.mode = HoldServer.MODE_SSE_HOLD;

        Scheduler previous = TextStreamUtil.getScheduler();
        TextStreamCancelTest.BlockedScheduler blocked = new TextStreamCancelTest.BlockedScheduler();
        TextStreamUtil.setScheduler(blocked.scheduler);
        try {
            Disposable disposable = http.execAsSseStream("GET").subscribe();

            Assertions.assertTrue(blocked.awaitQueued(5000), "read task should be queued");
            disposable.dispose();

            Assertions.assertTrue(server.clientClosed.await(5, TimeUnit.SECONDS), "connection should be closed after dispose");
        } finally {
            TextStreamUtil.setScheduler(previous);
            blocked.close();
        }
    }

    @Test
    public void jdk_dispatcherNeverRunsOnCaller() throws Exception {
        Field field = JdkHttpUtils.class.getDeclaredField("dispatcherLoader");
        field.setAccessible(true);
        JdkHttpDispatcherLoader loader = (JdkHttpDispatcherLoader) field.get(null);
        ExecutorService executor = loader.getDispatcher();

        if (executor instanceof ThreadPoolExecutor) {
            ThreadPoolExecutor tpe = (ThreadPoolExecutor) executor;
            Assertions.assertFalse(tpe.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.CallerRunsPolicy);
            Assertions.assertEquals(Integer.MAX_VALUE, tpe.getQueue().remainingCapacity() + tpe.getQueue().size());
            Assertions.assertTrue(tpe.allowsCoreThreadTimeOut());
        }
    }

    /**
     * 原始 socket 服务端：可感知客户端断开
     */
    static class HoldServer implements AutoCloseable {
        static final int MODE_HANG = 1;
        static final int MODE_SSE_HOLD = 2;

        final ServerSocket serverSocket;
        final CountDownLatch requestReceived = new CountDownLatch(1);
        final CountDownLatch clientClosed = new CountDownLatch(1);
        volatile int mode = MODE_HANG;
        final Thread thread;

        HoldServer() throws Exception {
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            thread = new Thread(this::run, "hold-server");
            thread.setDaemon(true);
            thread.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + serverSocket.getLocalPort() + path;
        }

        private void run() {
            try (Socket socket = serverSocket.accept()) {
                InputStream in = socket.getInputStream();
                readHeaders(in);
                requestReceived.countDown();

                if (mode == MODE_SSE_HOLD) {
                    OutputStream out = socket.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Transfer-Encoding: chunked\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    writeChunk(out, "data: hello\n\n");
                    out.flush();
                }

                // 等待客户端断开（read 返回 -1 或异常）
                socket.setSoTimeout(10_000);
                while (true) {
                    if (in.read() < 0) {
                        break;
                    }
                }
            } catch (Exception ignored) {
                //断开也会走这里
            } finally {
                clientClosed.countDown();
            }
        }

        private static void writeChunk(OutputStream out, String text) throws Exception {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            out.write((Integer.toHexString(bytes.length) + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }

        private static void readHeaders(InputStream in) throws Exception {
            int state = 0;
            int b;
            while ((b = in.read()) >= 0) {
                if (b == '\r' && (state == 0 || state == 2)) {
                    state++;
                } else if (b == '\n' && (state == 1 || state == 3)) {
                    state++;
                    if (state == 4) {
                        return;
                    }
                } else {
                    state = 0;
                }
            }
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (Exception ignored) {
                //ignore
            }
        }
    }
}
