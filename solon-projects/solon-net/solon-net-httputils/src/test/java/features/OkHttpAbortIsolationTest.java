package features;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.noear.solon.net.http.HttpResponse;
import org.noear.solon.net.http.HttpUtils;
import org.noear.solon.net.http.impl.okhttp.OkHttpUtils;

import java.util.concurrent.TimeUnit;

/**
 * OkHttp 响应中止只作用于产生它的请求：同一工具实例发出的多个请求互不影响
 *
 * @since 4.2
 */
public class OkHttpAbortIsolationTest {
    private MultiConnServer server;

    @BeforeEach
    public void setup() throws Exception {
        server = new MultiConnServer();
    }

    @AfterEach
    public void teardown() {
        server.close();
    }

    @Test
    public void sync_abortFirst_doesNotTouchSecond() throws Exception {
        HttpUtils http = new OkHttpUtils(server.url("/sse"));

        try (HttpResponse r1 = http.exec("GET");
             HttpResponse r2 = http.exec("GET")) {
            assertIsolated(r1, r2);
        }
    }

    @Test
    public void async_abortFirst_doesNotTouchSecond() throws Exception {
        HttpUtils http = new OkHttpUtils(server.url("/sse"));

        try (HttpResponse r1 = http.execAsync("GET").get(5, TimeUnit.SECONDS);
             HttpResponse r2 = http.execAsync("GET").get(5, TimeUnit.SECONDS)) {
            assertIsolated(r1, r2);
        }
    }

    @Test
    public void abortLater_doesNotTouchEarlier() throws Exception {
        HttpUtils http = new OkHttpUtils(server.url("/sse"));

        try (HttpResponse r1 = http.exec("GET");
             HttpResponse r2 = http.exec("GET")) {
            MultiConnServer.Conn c1 = server.awaitConn(0, 5000);
            MultiConnServer.Conn c2 = server.awaitConn(1, 5000);

            r2.abort();
            Assertions.assertTrue(c2.awaitClientClosed(3000), "aborted response's connection should be closed");
            Assertions.assertFalse(c1.awaitClientClosed(300), "earlier response must stay open");
            Assertions.assertEquals("data: hello", firstLine(r1));
        }
    }

    @Test
    public void redirect_abortHitsFinalRequest() throws Exception {
        HttpUtils http = new OkHttpUtils(server.url("/redirect"));

        try (HttpResponse resp = http.exec("GET")) {
            Assertions.assertEquals(200, resp.code());
            MultiConnServer.Conn target = server.awaitConn(1, 5000);
            Assertions.assertEquals("/sse", target.path);

            resp.abort();
            Assertions.assertTrue(target.awaitClientClosed(3000), "redirect target connection should be closed");
        }
    }

    private void assertIsolated(HttpResponse r1, HttpResponse r2) throws Exception {
        MultiConnServer.Conn c1 = server.awaitConn(0, 5000);
        MultiConnServer.Conn c2 = server.awaitConn(1, 5000);

        r1.abort();
        Assertions.assertTrue(c1.awaitClientClosed(3000), "aborted response's connection should be closed");
        Assertions.assertFalse(c2.awaitClientClosed(300), "other response of the same HttpUtils must stay open");
        Assertions.assertEquals("data: hello", firstLine(r2));

        r2.abort();
        Assertions.assertTrue(c2.awaitClientClosed(3000), "second response's connection should be closed");
    }

    private static String firstLine(HttpResponse resp) throws Exception {
        StringBuilder buf = new StringBuilder();
        int b;
        while ((b = resp.body().read()) >= 0 && b != '\n') {
            buf.append((char) b);
        }
        return buf.toString();
    }
}
