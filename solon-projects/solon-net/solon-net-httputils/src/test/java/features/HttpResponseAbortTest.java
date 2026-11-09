package features;

import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.ForwardingSource;
import okio.Okio;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.HttpResponseException;
import org.noear.solon.net.http.impl.jdk.JdkHttpResponse;
import org.noear.solon.net.http.impl.jdk.JdkHttpUtils;
import org.noear.solon.net.http.impl.okhttp.OkHttpResponse;
import org.noear.solon.net.http.impl.okhttp.OkHttpUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * HttpResponse.abort 各实现
 *
 * @since 4.2
 */
public class HttpResponseAbortTest {
    private static final String URL_TEXT = "http://127.0.0.1:1/x";

    @Test
    public void default_abort_closes() {
        MinimalResponse resp = new MinimalResponse(false);
        resp.abort();
        Assertions.assertEquals(1, resp.closeCount.get());
    }

    @Test
    public void default_abort_ignoresCloseFailure() {
        MinimalResponse resp = new MinimalResponse(true);
        resp.abort();
        Assertions.assertEquals(1, resp.closeCount.get());
    }

    @Test
    public void ok_abortWithoutCall_closesResponse() {
        AtomicInteger closes = new AtomicInteger();
        ForwardingSource source = new ForwardingSource(new Buffer()) {
            @Override
            public void close() throws IOException {
                closes.incrementAndGet();
                super.close();
            }
        };
        ResponseBody body = ResponseBody.create(MediaType.get("text/plain"), 0, Okio.buffer(source));

        // 没有可取消的 Call：退回关闭响应
        OkHttpResponse resp = new OkHttpResponse(new OkHttpUtils(URL_TEXT), 200, okResponse(body), null);
        resp.abort();

        Assertions.assertEquals(1, closes.get());
    }

    @Test
    public void ok_abortWithoutCall_ignoresCloseFailure() {
        // 没有 body 的 Response 在 close 时抛 IllegalStateException
        OkHttpResponse resp = new OkHttpResponse(new OkHttpUtils(URL_TEXT), 200, okResponse(null), null);
        Assertions.assertDoesNotThrow(resp::abort);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void ok_deprecatedConstructor_abortFallsBackToClose() {
        AtomicInteger closes = new AtomicInteger();
        ForwardingSource source = new ForwardingSource(new Buffer()) {
            @Override
            public void close() throws IOException {
                closes.incrementAndGet();
                super.close();
            }
        };
        ResponseBody body = ResponseBody.create(MediaType.get("text/plain"), 0, Okio.buffer(source));

        // 旧构造不带 Call：abort 退回关闭响应（不会去取消工具实例上别的请求）
        OkHttpResponse resp = new OkHttpResponse(new OkHttpUtils(URL_TEXT), 200, okResponse(body), null);
        resp.abort();

        Assertions.assertEquals(1, closes.get());
    }

    @Test
    public void jdk_abort_disconnectsOnceAndIgnoresFailure() throws Exception {
        FakeConnection conn = new FakeConnection();
        JdkHttpResponse resp = new JdkHttpResponse(new JdkHttpUtils(URL_TEXT), 200, conn);

        long t1 = System.currentTimeMillis();
        resp.abort();
        resp.abort();
        long t2 = System.currentTimeMillis();

        Assertions.assertTrue(t2 - t1 < 1000, "abort should not block caller");
        Assertions.assertTrue(conn.disconnected.await(3, TimeUnit.SECONDS), "should disconnect");
        Thread.sleep(100);
        Assertions.assertEquals(1, conn.disconnectCount.get(), "should disconnect only once");
    }

    /// //////////////

    private static Response okResponse(ResponseBody body) {
        return new Response.Builder()
                .request(new Request.Builder().url(URL_TEXT).build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build();
    }

    /**
     * 断开时抛异常的连接（abort 应忽略）
     */
    static class FakeConnection extends HttpURLConnection {
        final AtomicInteger disconnectCount = new AtomicInteger();
        final CountDownLatch disconnected = new CountDownLatch(1);

        FakeConnection() throws IOException {
            super(new URL(URL_TEXT));
        }

        @Override
        public void disconnect() {
            disconnectCount.incrementAndGet();
            disconnected.countDown();
            throw new IllegalStateException("disconnect failed");
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void connect() {
        }

        @Override
        public String getResponseMessage() {
            return "OK";
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            return Collections.emptyMap();
        }

        @Override
        public String getHeaderField(String name) {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    /**
     * 只实现抽象方法的响应：用于验证接口默认的 abort
     */
    static class MinimalResponse implements HttpResponse {
        final AtomicInteger closeCount = new AtomicInteger();
        final boolean closeFails;

        MinimalResponse(boolean closeFails) {
            this.closeFails = closeFails;
        }

        @Override
        public void close() throws IOException {
            closeCount.incrementAndGet();
            if (closeFails) {
                throw new IOException("close failed");
            }
        }

        @Override
        public Collection<String> headerNames() {
            return null;
        }

        @Override
        public String header(String name) {
            return null;
        }

        @Override
        public List<String> headers(String name) {
            return null;
        }

        @Override
        public Collection<String> cookieNames() {
            return null;
        }

        @Override
        public String cookie(String name) {
            return null;
        }

        @Override
        public List<String> cookies(String name) {
            return null;
        }

        @Override
        public Long contentLength() {
            return null;
        }

        @Override
        public String contentType() {
            return null;
        }

        @Override
        public Charset contentCharset() {
            return null;
        }

        @Override
        public List<String> cookies() {
            return null;
        }

        @Override
        public int code() {
            return 0;
        }

        @Override
        public String message() {
            return null;
        }

        @Override
        public InputStream body() {
            return null;
        }

        @Override
        public byte[] bodyAsBytes() {
            return null;
        }

        @Override
        public String bodyAsString() {
            return null;
        }

        @Override
        public <T> T bodyAsBean(Type type) {
            return null;
        }

        @Override
        public HttpResponseException createError() {
            return null;
        }

        @Override
        public Map<String, List<String>> headerMap() {
            return null;
        }
    }
}
