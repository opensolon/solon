package features;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 原始 socket 测试服务端：支持多连接，按连接记录请求路径与客户端断开
 * <ul>
 *   <li>/sse：返回一条 SSE 事件后保持连接，直到客户端断开</li>
 *   <li>/once：返回一条 SSE 事件（data: a）后由服务端关闭连接</li>
 *   <li>/redirect：302 跳到 /sse，服务端关闭连接</li>
 * </ul>
 *
 * @since 4.2
 */
class MultiConnServer implements AutoCloseable {
    final ServerSocket serverSocket;
    final List<Conn> conns = new CopyOnWriteArrayList<>();
    private final Thread acceptor;

    MultiConnServer() throws Exception {
        serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        acceptor = new Thread(this::acceptLoop, "multi-conn-server");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    String url(String path) {
        return "http://127.0.0.1:" + serverSocket.getLocalPort() + path;
    }

    /**
     * 已收到的请求数
     */
    int requests() {
        int n = 0;
        for (Conn c : conns) {
            if (c.path != null) {
                n++;
            }
        }
        return n;
    }

    /**
     * 等待收到 n 个请求，返回第 index 个连接
     */
    Conn awaitConn(int index, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (conns.size() > index && conns.get(index).requested.await(10, TimeUnit.MILLISECONDS)) {
                return conns.get(index);
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no request #" + index + " within " + timeoutMs + "ms, got " + requests());
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                Conn conn = new Conn(socket);
                conns.add(conn);
                Thread t = new Thread(conn::serve, "multi-conn-" + conns.size());
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                return;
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
        for (Conn c : conns) {
            try {
                c.socket.close();
            } catch (Exception ignored) {
                //ignore
            }
        }
    }

    static class Conn {
        final Socket socket;
        final CountDownLatch requested = new CountDownLatch(1);
        final CountDownLatch clientClosed = new CountDownLatch(1);
        volatile String path;

        Conn(Socket socket) {
            this.socket = socket;
        }

        boolean awaitClientClosed(long timeoutMs) throws InterruptedException {
            return clientClosed.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        void serve() {
            try {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                String head = readHead(in);
                String line = head.substring(0, head.indexOf("\r\n"));
                path = line.split(" ")[1];
                requested.countDown();

                if (path.startsWith("/redirect")) {
                    out.write(("HTTP/1.1 302 Found\r\nLocation: /sse\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return;
                }

                if (path.startsWith("/once")) {
                    byte[] body = "data: a\n\n".getBytes(StandardCharsets.UTF_8);
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: " + body.length +
                            "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    out.write(body);
                    out.flush();
                    return;
                }

                // /sse：发一条事件后保持，直到客户端断开
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                byte[] chunk = "data: hello\n\n".getBytes(StandardCharsets.UTF_8);
                out.write((Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(chunk);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                out.flush();

                socket.setSoTimeout(10_000);
                while (in.read() >= 0) {
                    //等待客户端断开
                }
            } catch (Exception ignored) {
                //断开也会走这里
            } finally {
                clientClosed.countDown();
                try {
                    socket.close();
                } catch (Exception ignored) {
                    //ignore
                }
            }
        }

        private static String readHead(InputStream in) throws Exception {
            StringBuilder buf = new StringBuilder();
            int b;
            while ((b = in.read()) >= 0) {
                buf.append((char) b);
                if (buf.length() >= 4 && buf.substring(buf.length() - 4).equals("\r\n\r\n")) {
                    break;
                }
            }
            return buf.toString();
        }
    }
}
