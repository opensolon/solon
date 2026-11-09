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
package org.noear.solon.net.http;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Http 响应
 *
 * @author noear
 * @since 2.8
 */
public interface HttpResponse extends Closeable {
    /**
     * 获取头名
     */
    Collection<String> headerNames();

    /**
     * 获取头值
     */
    String header(String name);

    /**
     * 获取头值数组
     */
    List<String> headers(String name);

    /**
     * 获取饼名
     */
    Collection<String> cookieNames();

    /**
     * 获取饼值
     */
    String cookie(String name);

    /**
     * 获取饼值数组
     */
    List<String> cookies(String name);

    /**
     * 获取内容长度
     */
    Long contentLength();

    /**
     * 获取内容类型
     */
    String contentType();

    /**
     * 获取内容字符集
     */
    Charset contentCharset();

    /**
     * 获取小饼数组
     */
    List<String> cookies();

    /**
     * 获取状态代码
     */
    int code();

    /**
     * 获取状态消息
     */
    String message();

    /**
     * 获取响应主体
     */
    InputStream body();

    /**
     * 获取响应主体并转为字节数组
     */
    byte[] bodyAsBytes() throws IOException;

    /**
     * 获取响应主体并转为字符串
     */
    String bodyAsString() throws IOException;

    /**
     * 获取响应主体并转为对象
     */
    <T> T bodyAsBean(Type type) throws IOException;

    /**
     * 创建响应异常
     */
    HttpResponseException createError();

    /**
     * 获取所有响应头信息
     *
     * @return 全部 header
     */
    Map<String, List<String>> headerMap();

    /**
     * 中止响应（断开底层连接，不归还连接池）
     * <p>用于取消正在读取的流：另一线程阻塞在读取上时，{@link #close()} 可能要等读取返回才能拿到锁，
     * abort 则断开连接，使阻塞的读取尽快抛出异常退出。可从任意线程调用，可重复调用，不阻塞调用方。</p>
     * <p>注意：abort 只负责断开，不代替 close。中止后仍需调用 {@link #close()} 释放响应
     * （通常由读取方在退出读取后调用）。断开的及时性因实现而异：OkHttp 立即断开；
     * JDK HttpURLConnection 要等阻塞中的读取返回（下一段数据到达或读超时）。默认实现直接调用 close。</p>
     *
     * @since 4.2
     */
    default void abort() {
        try {
            close();
        } catch (IOException ignored) {
            //ignore
        }
    }
}