package features;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.HttpResponseException;
import org.noear.solon.net.http.HttpUtils;
import org.noear.solon.net.http.impl.jdk.JdkHttpUtils;
import org.noear.solon.net.http.impl.okhttp.OkHttpUtils;
import org.noear.solon.net.http.textstream.ServerSentEvent;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * execAsSseStream / execAsLineStream：订阅时才发请求；被丢弃 / 出错的响应会被关闭
 *
 * @since 4.2
 */
public class ExecAsStreamDeferTest {
    private static final String URL_TEXT = "http://127.0.0.1:1/x";
    private MultiConnServer server;

    @BeforeEach
    public void setup() throws Exception {
        server = new MultiConnServer();
    }

    @AfterEach
    public void teardown() {
        server.close();
    }

    /// ////////////// 真实请求：不订阅不发，每次订阅各发一次

    @Test
    public void ok_sse_requestsOnSubscribe() throws Exception {
        requestsOnSubscribe(new OkHttpUtils(server.url("/once")), true);
    }

    @Test
    public void jdk_sse_requestsOnSubscribe() throws Exception {
        requestsOnSubscribe(new JdkHttpUtils(server.url("/once")), true);
    }

    @Test
    public void ok_line_requestsOnSubscribe() throws Exception {
        requestsOnSubscribe(new OkHttpUtils(server.url("/once")), false);
    }

    @Test
    public void jdk_line_requestsOnSubscribe() throws Exception {
        requestsOnSubscribe(new JdkHttpUtils(server.url("/once")), false);
    }

    private void requestsOnSubscribe(HttpUtils http, boolean sse) throws Exception {
        Flux<String> flux = sse
                ? http.execAsSseStream("GET").map(ServerSentEvent::getData)
                : http.execAsLineStream("GET").filter(s -> !s.isEmpty());

        Thread.sleep(300);
        Assertions.assertEquals(0, server.requests(), "should not request before subscribe");

        String expected = sse ? "a" : "data: a";
        Assertions.assertEquals(Collections.singletonList(expected), flux.collectList().block(Duration.ofSeconds(5)));
        Assertions.assertEquals(1, server.requests());

        // 再订阅一次：重新发请求（而不是重放已读完的响应）
        Assertions.assertEquals(Collections.singletonList(expected), flux.collectList().block(Duration.ofSeconds(5)));
        Assertions.assertEquals(2, server.requests());
    }

    @Test
    public void ok_retry_resendsRequest() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<String> data = new OkHttpUtils(server.url("/once")).execAsSseStream("GET")
                .map(ServerSentEvent::getData)
                .doOnNext(d -> {
                    if (attempts.incrementAndGet() == 1) {
                        throw new IllegalStateException("first attempt fails");
                    }
                })
                .retry(1)
                .collectList()
                .block(Duration.ofSeconds(5));

        Assertions.assertEquals(Collections.singletonList("a"), data);
        Assertions.assertEquals(2, server.requests(), "retry should send a new request");
    }

    /// ////////////// 桩：控制 execAsync 的结果

    @Test
    public void stub_noSubscribe_noExec() {
        StubHttp http = new StubHttp(CompletableFuture::new);
        http.execAsSseStream("GET");
        http.execAsLineStream("GET");
        Assertions.assertEquals(0, http.execCount.get());
    }

    @Test
    public void sse_cancelledThenResponseArrives_responseClosed() {
        cancelledThenResponseArrives(true);
    }

    @Test
    public void line_cancelledThenResponseArrives_responseClosed() {
        cancelledThenResponseArrives(false);
    }

    /**
     * 取消与响应到达竞争：取消时 future 没能被取消（已在完成途中），随后响应到达。该响应被丢弃，必须关闭
     */
    private void cancelledThenResponseArrives(boolean sse) {
        CompletableFuture<HttpResponse> future = new CompletableFuture<HttpResponse>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                return false; //模拟：取消没赶上
            }
        };
        StubHttp http = new StubHttp(() -> future);

        Disposable disposable = (sse ? http.execAsSseStream("GET") : http.execAsLineStream("GET")).subscribe();
        Assertions.assertEquals(1, http.execCount.get());
        disposable.dispose();

        CountingResponse resp = new CountingResponse(200);
        future.complete(resp);

        Assertions.assertEquals(1, resp.closeCount.get(), "discarded response should be closed");
    }

    @Test
    public void sse_errorStatus_closesAndErrors() {
        errorStatus(true);
    }

    @Test
    public void line_errorStatus_closesAndErrors() {
        errorStatus(false);
    }

    private void errorStatus(boolean sse) {
        CountingResponse resp = new CountingResponse(500);
        StubHttp http = new StubHttp(() -> CompletableFuture.completedFuture(resp));

        Flux<?> flux = sse ? http.execAsSseStream("GET") : http.execAsLineStream("GET");
        Assertions.assertThrows(HttpResponseException.class, () -> flux.blockLast(Duration.ofSeconds(5)));
        Assertions.assertEquals(1, resp.closeCount.get());
    }

    @Test
    public void sse_parserFails_closesAndErrors() {
        parserFails(true);
    }

    @Test
    public void line_parserFails_closesAndErrors() {
        parserFails(false);
    }

    private void parserFails(boolean sse) {
        CountingResponse resp = new CountingResponse(200) {
            @Override
            public InputStream body() {
                throw new IllegalStateException("no body");
            }
        };
        StubHttp http = new StubHttp(() -> CompletableFuture.completedFuture(resp));

        Flux<?> flux = sse ? http.execAsSseStream("GET") : http.execAsLineStream("GET");
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> flux.blockLast(Duration.ofSeconds(5)));
        Assertions.assertEquals("no body", e.getMessage());
        Assertions.assertEquals(1, resp.closeCount.get());
    }

    @Test
    public void sse_setsAcceptHeaders() {
        StubHttp http = new StubHttp(CompletableFuture::new);
        http.execAsSseStream("GET");
        Assertions.assertEquals(Arrays.asList("text/event-stream", "no-cache"),
                Arrays.asList(http.headerOf("Accept"), http.headerOf("Cache-Control")));
    }

    /// //////////////

    static class StubHttp extends JdkHttpUtils {
        final AtomicInteger execCount = new AtomicInteger();
        final Supplier<CompletableFuture<HttpResponse>> futures;

        StubHttp(Supplier<CompletableFuture<HttpResponse>> futures) {
            super(URL_TEXT);
            this.futures = futures;
        }

        @Override
        public CompletableFuture<HttpResponse> execAsync(String method) {
            execCount.incrementAndGet();
            return futures.get();
        }

        String headerOf(String name) {
            return _headers.get(name);
        }
    }

    static class CountingResponse extends HttpResponseAbortTest.MinimalResponse {
        private final int code;

        CountingResponse(int code) {
            super(false);
            this.code = code;
        }

        @Override
        public int code() {
            return code;
        }

        @Override
        public HttpResponseException createError() {
            try {
                return new HttpResponseException(this, "GET", new URL(URL_TEXT));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
