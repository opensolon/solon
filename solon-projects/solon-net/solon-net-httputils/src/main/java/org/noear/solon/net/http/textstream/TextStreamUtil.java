/*
 * Copyright 2017-2025 noear.org and authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.noear.solon.net.http.textstream;

import org.noear.solon.Solon;
import org.noear.solon.Utils;
import org.noear.solon.core.util.RunUtil;
import org.noear.solon.core.util.ThreadsUtil;
import org.noear.solon.net.http.HttpConfiguration;
import org.noear.solon.net.http.HttpResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * 文本流解析工具 (Reactor 驱动版)
 *
 * @author noear
 * @since 3.1
 * @since 3.9.1
 * @since 4.2 读取调度器可配置（默认独立的 http-stream 调度器，不再占用全局 boundedElastic）
 */
public class TextStreamUtil {
    private static volatile Scheduler scheduler;

    /**
     * 获取流读取调度器
     * <p>每一路流在读取期间会占用该调度器的一个线程（阻塞读）。默认：开启虚拟线程时为虚拟线程，
     * 否则为独立的 bounded elastic（线程上限取 max(maxRequests, 10*CPU)）。</p>
     */
    public static Scheduler getScheduler() {
        if (scheduler == null) {
            Utils.locker().lock();
            try {
                if (scheduler == null) {
                    scheduler = createDefaultScheduler();
                }
            } finally {
                Utils.locker().unlock();
            }
        }

        return scheduler;
    }

    /**
     * 设置流读取调度器（建议在首次请求前设置；已在运行的流不受影响）
     */
    public static void setScheduler(Scheduler scheduler) {
        TextStreamUtil.scheduler = scheduler;
    }

    private static Scheduler createDefaultScheduler() {
        if (Solon.appIf(app -> app.cfg().isEnabledVirtualThreads())) {
            return Schedulers.fromExecutorService(ThreadsUtil.newVirtualThreadPerTaskExecutor("http-stream-"), "http-stream");
        } else {
            int maxThreads = Math.max(HttpConfiguration.getMaxRequests(), 10 * Runtime.getRuntime().availableProcessors());
            return Schedulers.newBoundedElastic(maxThreads, Schedulers.DEFAULT_BOUNDED_ELASTIC_QUEUESIZE, "http-stream", 60, true);
        }
    }

    /**
     * 将输入流解析为逐行文本流 Flux
     */
    public static Flux<String> parseLineStream(InputStream inputStream) {
        Runnable closer = () -> RunUtil.runAndTry(inputStream::close);
        return parseLineStream(inputStream, null, closer, closer);
    }

    /**
     * 将 HTTP 响应解析为逐行文本流 Flux
     * <p>流结束/出错时关闭 response 以归还连接；取消时中止连接（{@link HttpResponse#abort()}）</p>
     */
    public static Flux<String> parseLineStream(HttpResponse response) {
        return parseLineStream(response.body(), response.contentCharset(), response::abort, () -> abortAndClose(response))
                .doFinally(signal -> closeUnlessCancelled(response, signal));
    }

    private static final int DEFAULT_BUFFER_SIZE = 256;

    private static Flux<String> parseLineStream(InputStream inputStream, Charset charset, Runnable aborter, Runnable closer) {
        Charset finalCharset = (charset == null) ? Charset.forName(Solon.encoding()) : charset;

        return guarded(aborter, closer, (sink, guard) -> {
            CloseTrackableBufferedReader reader = new CloseTrackableBufferedReader(new InputStreamReader(inputStream, finalCharset), 1024);

            try {
                String line;
                while (!sink.isCancelled() && !reader.isClosed() && (line = reader.readLine()) != null) {
                    sink.next(line);
                }
                sink.complete();
            } catch (Exception e) {
                // 如果已取消（超时等），不向下游传播错误
                if (!sink.isCancelled()) {
                    sink.error(e);
                }
            } finally {
                // 先标记结束（之后的取消不再中止），再在读取线程上关闭（不与 readLine 抢锁）
                guard.finish();
                RunUtil.runAndTry(reader::close);
            }
        });
    }


    /**
     * 将输入流解析为 SSE 事件流 Flux
     */
    public static Flux<ServerSentEvent> parseSseStream(InputStream inputStream) {
        Runnable closer = () -> RunUtil.runAndTry(inputStream::close);
        return parseSseStream(inputStream, null, closer, closer);
    }

    /**
     * 将 HTTP 响应解析为 SSE 事件流 Flux
     * <p>流结束/出错时关闭 response 以归还连接；取消时中止连接（{@link HttpResponse#abort()}）</p>
     */
    public static Flux<ServerSentEvent> parseSseStream(HttpResponse response) {
        return parseSseStream(response.body(), response.contentCharset(), response::abort, () -> abortAndClose(response))
                .doFinally(signal -> closeUnlessCancelled(response, signal));
    }

    private static Flux<ServerSentEvent> parseSseStream(InputStream inputStream, Charset charset, Runnable aborter, Runnable closer) {
        Charset finalCharset = (charset == null) ? Charset.forName(Solon.encoding()) : charset;

        return guarded(aborter, closer, (sink, guard) -> {
            CloseTrackableBufferedReader reader = new CloseTrackableBufferedReader(new InputStreamReader(inputStream, finalCharset), 1024);

            // SSE 上下文
            Map<String, String> meta = new HashMap<>();
            StringBuilder data = new StringBuilder();

            try {
                String line;
                while (!sink.isCancelled() && !reader.isClosed() && (line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        // 1. 遇到空行：只要 meta 或 data 有内容，就分派事件
                        if (data.length() > 0 || !meta.isEmpty()) {
                            String dataStr = data.toString();
                            ServerSentEvent event = new ServerSentEvent(new HashMap<>(meta), dataStr);
                            sink.next(event);

                            meta.clear();
                            data.setLength(0);

                            // 使用 trim 后的 event.getData() 进行 [DONE] 检测，
                            // 与 ServerSentEvent 构造器内 data.trim() 保持一致
                            if ("[DONE]".equals(event.getData())) {
                                sink.complete();
                                return;
                            }
                        }
                    } else if (line.startsWith(":")) {
                        // 2. 忽略注释行
                        continue;
                    } else {
                        // 3. 通用解析逻辑：拆分 name 和 value
                        int flagIdx = line.indexOf(':');
                        String name, value;
                        if (flagIdx > -1) {
                            name = line.substring(0, flagIdx);
                            int valIdx = flagIdx + 1;
                            // 规范：如果冒号后紧跟一个空格，则去掉该空格
                            if (line.length() > valIdx && line.charAt(valIdx) == ' ') {
                                valIdx++;
                            }
                            value = line.substring(valIdx);
                        } else {
                            name = line;
                            value = "";
                        }

                        // 4. 根据字段名分发
                        if ("data".equals(name)) {
                            if (data.length() > 0) data.append("\n");
                            data.append(value);
                        } else {
                            // event, id, retry 等都在这里
                            meta.put(name, value);
                        }
                    }
                }
                sink.complete();
            } catch (Exception e) {
                // 如果已取消（超时等），不向下游传播错误
                if (!sink.isCancelled()) {
                    sink.error(e);
                }
            } finally {
                // 先标记结束（之后的取消不再中止），再在读取线程上关闭（不与 readLine 抢锁）
                guard.finish();
                RunUtil.runAndTry(reader::close);
            }
        });
    }

    /**
     * 构建带取消保护的读取流（每次订阅独立）
     * <ul>
     *   <li>读取任务还没被调度执行就取消：由取消方关闭流（读取任务之后不会再读）。</li>
     *   <li>读取已开始时取消：只中止连接，流由读取线程退出时关闭，避免取消方与阻塞中的 readLine 抢锁。</li>
     *   <li>不用 subscribeOn：取消时 subscribeOn 会立即把工作线程归还给调度器，而无法即时打断的阻塞读取
     *   （如 JDK 实现）还占着这个线程，后续的流会排在它后面等。这里直接 schedule 且取消时不 dispose，
     *   线程要等读取真正结束才归还。</li>
     * </ul>
     */
    private static <T> Flux<T> guarded(Runnable aborter, Runnable closer, BiConsumer<FluxSink<T>, ReadGuard> reading) {
        return Flux.defer(() -> {
            ReadGuard guard = new ReadGuard(aborter, closer);

            return Flux.<T>create(sink -> {
                        try {
                            getScheduler().schedule(() -> {
                                if (guard.tryStart()) {
                                    reading.accept(sink, guard);
                                }
                                //else: 读取前已取消，流已由取消方关闭
                            });
                        } catch (RejectedExecutionException e) {
                            // 调度器已满或已关闭：释放流并报错
                            guard.cancel();
                            sink.error(e);
                        }
                    }, FluxSink.OverflowStrategy.BUFFER)
                    .doOnCancel(guard::cancel);
        });
    }

    private static void closeUnlessCancelled(HttpResponse response, SignalType signal) {
        // 取消时由 ReadGuard 处理（读取中 abort / 未开始读 close）；这里再 close 可能与阻塞中的读取抢锁
        if (signal != SignalType.CANCEL) {
            RunUtil.runAndTry(response::close);
        }
    }

    private static void abortAndClose(HttpResponse response) {
        // 没有读取线程：先中止（不复用连接），再关闭以释放响应资源
        RunUtil.runAndTry(response::abort);
        RunUtil.runAndTry(response::close);
    }

    /**
     * 读取线程与取消方之间的流所有权协调（二者只有一方能拿到"未开始"状态）
     */
    static final class ReadGuard {
        private static final int IDLE = 0;
        private static final int READING = 1;
        private static final int CANCELLED = 2;
        private static final int FINISHED = 3;

        private final AtomicInteger state = new AtomicInteger(IDLE);
        private final Runnable aborter;
        private final Runnable closer;

        ReadGuard(Runnable aborter, Runnable closer) {
            this.aborter = aborter;
            this.closer = closer;
        }

        /**
         * 读取线程开始读取前调用；返回 false 表示已取消，不应再读
         */
        boolean tryStart() {
            return state.compareAndSet(IDLE, READING);
        }

        /**
         * 读取线程结束读取、关闭流之前调用；之后的取消不再中止连接（流已读完，避免关闭后再断开）
         */
        void finish() {
            state.compareAndSet(READING, FINISHED);
        }

        /**
         * 取消（只生效一次；读取已结束时什么都不做）
         */
        void cancel() {
            if (state.compareAndSet(IDLE, CANCELLED)) {
                // 读取任务还没开始（也不会再开始）：直接关闭
                closer.run();
            } else if (state.compareAndSet(READING, CANCELLED)) {
                // 读取中：只中止连接，让阻塞的读取尽快抛错退出，由读取线程关闭流
                aborter.run();
            }
        }
    }
}
