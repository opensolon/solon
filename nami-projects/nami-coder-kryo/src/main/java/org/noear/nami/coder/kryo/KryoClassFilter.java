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
package org.noear.nami.coder.kryo;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Kryo 反序列化类过滤器（与 solon-serialization-kryo 的同名类保持一致）
 *
 * 响应体来自远端服务，属于不可信数据：解码时只允许白名单里的类被实例化。
 * 业务自己的类型（如 DTO、异常）需要由应用放行：
 *
 * - 配置：solon.nami.kryo.allow（逗号分隔，可多个规则）
 * - 代码：KryoDecoder.instance.classFilter().allow("com.yourapp.")
 *
 * 规则写法：以 "." 结尾的是包前缀（含子包）；否则只匹配这一个类及其内部类（类名后紧跟 "$"）。
 *
 * @author noear
 * @since 4.3.0
 */
public class KryoClassFilter {

    private final Set<String> allowPatterns = new LinkedHashSet<>();
    private final Set<String> denyPatterns = new LinkedHashSet<>();
    private boolean allowAll;

    /**
     * 默认规则：放行 JDK 基础类型（字符串、数字、集合、日期等），拒绝其它一切类
     */
    public static KryoClassFilter defaults() {
        KryoClassFilter f = new KryoClassFilter();
        f.allow("java.lang.");
        f.allow("java.util.");
        f.allow("java.time.");
        f.allow("java.math.");
        f.allow("java.net.URI");
        f.allow("java.net.URL");
        f.allow("java.net.InetAddress");
        f.allow("java.net.Inet4Address");
        f.allow("java.net.Inet6Address");
        f.allow("java.sql.");

        f.deny("java.lang.Runtime");
        f.deny("java.lang.Process");
        f.deny("java.lang.ProcessBuilder");
        f.deny("java.lang.ProcessImpl");
        f.deny("java.lang.UNIXProcess");
        f.deny("javax.management.");
        f.deny("javax.naming.");
        f.deny("javax.script.");
        f.deny("com.sun.rowset.");
        f.deny("sun.reflect.annotation.");
        f.deny("sun.rmi.");
        f.deny("java.rmi.");
        return f;
    }

    /**
     * 不做限制的规则（回到加过滤器之前的行为，仅建议在完全可信的内网环境使用）
     */
    public static KryoClassFilter unrestricted() {
        KryoClassFilter f = new KryoClassFilter();
        f.allowAll = true;
        return f;
    }

    /**
     * 追加放行规则
     */
    public KryoClassFilter allow(String pattern) {
        if (pattern != null && pattern.length() > 0) {
            allowPatterns.add(pattern);
        }
        return this;
    }

    /**
     * 追加拒绝规则（优先于放行规则）
     */
    public KryoClassFilter deny(String pattern) {
        if (pattern != null && pattern.length() > 0) {
            denyPatterns.add(pattern);
        }
        return this;
    }

    /**
     * 是否放行全部类（拒绝规则仍然生效）
     */
    public KryoClassFilter allowAll(boolean allowAll) {
        this.allowAll = allowAll;
        return this;
    }

    public boolean isAllowAll() {
        return allowAll;
    }

    /**
     * 类名是否允许被反序列化（数组按元素类判断）
     */
    public boolean isAllowed(String className) {
        if (className == null || className.length() == 0) {
            return false;
        }

        String t = className;
        while (t.length() > 0 && t.charAt(0) == '[') {
            t = t.substring(1);
        }
        if (t.length() == 0) {
            return false;
        }
        if (t.length() == 1) {
            return true;
        }
        if (t.charAt(0) == 'L' && t.charAt(t.length() - 1) == ';') {
            t = t.substring(1, t.length() - 1);
        }

        for (String deny : denyPatterns) {
            if (matches(t, deny)) {
                return false;
            }
        }
        if (allowAll) {
            return true;
        }
        for (String allow : allowPatterns) {
            if (matches(t, allow)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(String name, String pattern) {
        if (pattern.endsWith(".")) {
            return name.startsWith(pattern);
        }
        if (name.equals(pattern)) {
            return true;
        }
        return name.length() > pattern.length()
                && name.startsWith(pattern)
                && name.charAt(pattern.length()) == '$';
    }
}
