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
package features.solon;

import org.junit.jupiter.api.Test;
import org.noear.solon.annotation.Condition;
import org.noear.solon.core.AppContext;
import org.noear.solon.core.Props;
import org.noear.solon.core.util.ConditionUtil;
import org.noear.solon.core.util.SnelUtil;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @Condition(onExpression) / SnelUtil 对 Props 的 kebab-case 与 camelCase 宽松匹配。
 * <p>
 * 回归：4.0.4 取消 `xxx-yyy` 物理双写后，SnelUtil 仍把 Props 当普通 Map
 * （走 {@code Map#get(Object)}，只认物理键），导致
 * {@code @Condition(onExpression = "${aliyun.oss.accessKeyId}")}
 * 在配置为 {@code aliyun.oss.access-key-id} 时不生效。
 *
 * @author noear
 * @since 4.2.0
 */
public class ConditionExpressionRelaxedTest {
    // ---------------------------------------------------------------
    // 条件注解（issue 场景）
    // ---------------------------------------------------------------

    @Condition(onExpression = "${aliyun.oss.accessKeyId}")
    static class ExprCamel {
    }

    @Condition(onExpression = "${aliyun.oss.access-key-id}")
    static class ExprKebab {
    }

    @Condition(onExpression = "${aliyun.oss.accessKeyId} == 'abc'")
    static class ExprCamelEq {
    }

    @Condition(onExpression = "${aliyun.oss.access-key-id} == 'abc'")
    static class ExprKebabEq {
    }

    @Condition(onProperty = "${aliyun.oss.accessKeyId}")
    static class PropCamel {
    }

    @Condition(onProperty = "${aliyun.oss.access-key-id} == abc")
    static class PropKebabEq {
    }

    private static AppContext ctxWith(String key, String value) {
        AppContext context = new AppContext(new Props());
        context.cfg().setProperty(key, value);
        return context;
    }

    private static AppContext kebabCtx() {
        return ctxWith("aliyun.oss.access-key-id", "abc");
    }

    /**
     * issue 主场景：配置写中划线，表达写驼峰，条件必须通过
     */
    @Test
    public void onExpression_camelExpr_kebabProp() {
        assertTrue(ConditionUtil.test(kebabCtx(), ExprCamel.class));
        assertTrue(ConditionUtil.test(kebabCtx(), ExprCamelEq.class));
    }

    /**
     * 反方向同样宽松：配置写驼峰，表达写中划线
     */
    @Test
    public void onExpression_kebabExpr_camelProp() {
        AppContext context = ctxWith("aliyun.oss.accessKeyId", "abc");

        assertTrue(ConditionUtil.test(context, ExprKebab.class));
        assertTrue(ConditionUtil.test(context, ExprKebabEq.class));
    }

    /**
     * 精确键仍然优先（同名两种写法并存时，不串值）
     */
    @Test
    public void onExpression_exactKeyWins() {
        AppContext context = new AppContext(new Props());
        context.cfg().setProperty("aliyun.oss.access-key-id", "kebab");
        context.cfg().setProperty("aliyun.oss.accessKeyId", "camel");

        // 各自取到自己的物理键
        assertEquals("camel",
                SnelUtil.eval("${aliyun.oss.accessKeyId}", context.cfg()));
        assertEquals("kebab",
                SnelUtil.eval("${aliyun.oss.access-key-id}", context.cfg()));
    }

    /**
     * 属性确实不存在时，条件仍不通过（不能因为宽松匹配而误通过）
     */
    @Test
    public void onExpression_missingProp() {
        AppContext empty = new AppContext(new Props());
        assertFalse(ConditionUtil.test(empty, ExprCamel.class));
        assertFalse(ConditionUtil.test(empty, ExprKebab.class));

        // 仅有其它键
        AppContext other = ctxWith("aliyun.oss.other-key", "abc");
        assertFalse(ConditionUtil.test(other, ExprCamel.class));
    }

    /**
     * 旧 onProperty 模式（同样走 getByExpr）保持兼容
     */
    @Test
    public void onProperty_relaxed() {
        assertTrue(ConditionUtil.test(kebabCtx(), PropCamel.class));
        assertTrue(ConditionUtil.test(kebabCtx(), PropKebabEq.class));
        assertFalse(ConditionUtil.test(new AppContext(new Props()), PropCamel.class));
    }

    // ---------------------------------------------------------------
    // SnelUtil 各入口
    // ---------------------------------------------------------------

    /**
     * eval（求值表达式）
     */
    @Test
    public void snelUtil_eval_relaxed() {
        Props props = new Props();
        props.setProperty("aliyun.oss.access-key-id", "abc");

        assertEquals("abc", SnelUtil.eval("${aliyun.oss.accessKeyId}", props));
        assertEquals("abc", SnelUtil.eval("${aliyun.oss.access-key-id}", props));
        //无值时为模板默认值（空串），不是误取到别处
        assertEquals("", String.valueOf(SnelUtil.eval("${aliyun.oss.secretKeyId}", props)));
    }

    /**
     * evalTmpl / render（#{} 模板）
     */
    @Test
    public void snelUtil_evalTmpl_relaxed() {
        Props props = new Props();
        props.setProperty("aliyun.oss.access-key-id", "abc");

        //#{name} 走变量节点（单段名），由宽松上下文取值
        props.setProperty("access-key-id", "abc");
        assertEquals("k=abc", SnelUtil.evalTmpl("k=#{accessKeyId}", props));
        assertEquals("k=abc", SnelUtil.render("k=#{accessKeyId}", props));
    }

    /**
     * 非 Properties 的普通 Map 不受影响：仍为物理键语义
     */
    @Test
    public void plainMap_notRelaxed() {
        Map<String, String> model = new HashMap<>();
        model.put("aliyun.oss.access-key-id", "abc");

        assertNotEquals("abc", String.valueOf(SnelUtil.eval("${aliyun.oss.accessKeyId}", model)));
        assertEquals("abc", SnelUtil.eval("${aliyun.oss.access-key-id}", model));
    }

    /**
     * Properties（非 Props）同样宽松
     */
    @Test
    public void plainProperties_relaxed() {
        java.util.Properties props = new java.util.Properties();
        props.setProperty("aliyun.oss.access-key-id", "abc");

        assertEquals("abc", SnelUtil.eval("${aliyun.oss.accessKeyId}", props));
    }

    /**
     * 宽松匹配不能吞掉模板默认值：${key:def}
     */
    @Test
    public void snelUtil_defaultValue_kept() {
        Props props = new Props();
        props.setProperty("aliyun.oss.access-key-id", "abc");

        //命中时用实际值
        assertEquals("abc", SnelUtil.eval("${aliyun.oss.accessKeyId:def}", props));
        //未命中时用默认值（不受宽松匹配影响）
        assertEquals("def", SnelUtil.eval("${aliyun.oss.secretKeyId:def}", props));
        assertEquals("def", SnelUtil.eval("${aliyun.oss.secret-key-id:def}", props));
    }

    /**
     * defaults 链上的宽松（子 Props 无物理键，父里有 kebab）
     */
    @Test
    public void snelUtil_defaultsChain_relaxed() {
        Properties parent = new Properties();
        parent.setProperty("aliyun.oss.access-key-id", "from-parent");

        Props props = new Props(parent);

        assertEquals("from-parent", SnelUtil.eval("${aliyun.oss.accessKeyId}", props));
        assertEquals("from-parent", SnelUtil.eval("${aliyun.oss.access-key-id}", props));
    }

    /**
     * 非 String 值（put 进去的对象）：按物理键取（宽松只作用于 String 配置值）。
     * <p>
     * 与 {@code SnEL.eval} 保持同口径：都不为对象值做别名解析。
     */
    @Test
    public void snelUtil_typedValue_physicalOnly() {
        Props props = new Props();
        props.put("cache.max-size", 32);

        assertEquals("32", SnelUtil.eval("${cache.max-size}", props));
        //对象值不做别名解析（与 SnEL.eval 一致；4.0.3 的物理双写也只发生在 setProperty 层）
        assertEquals("", SnelUtil.eval("${cache.maxSize}", props));
        //未命中时不误取
        assertEquals("", SnelUtil.eval("${cache.ttlMs}", props));
    }

    /**
     * 对象值的旧 ${} 模板链路（回归：检测器只看 String 配置时，对象值会被当成缺失，
     * 单段名会抛 Missing tmpl parameter，带点名会被吞成空串）
     */
    @Test
    public void snelUtil_evalTmpl_typedValue() {
        Props props = new Props();
        props.put("count", 32);
        props.put("cache.ttl", 60);

        assertEquals("32", SnelUtil.evalTmpl("${count}", props));
        assertEquals("60", SnelUtil.evalTmpl("${cache.ttl}", props));
        assertEquals("n=32,ttl=60", SnelUtil.evalTmpl("n=${count},ttl=${cache.ttl}", props));

        //String 配置值同样生效（原有的宽松匹配不能因此失效）
        props.setProperty("cache.max-size", "10");
        assertEquals("10", SnelUtil.evalTmpl("${cache.maxSize}", props));
    }

    /**
     * 旧 ${} 模板链路（AppContext.resolvePlaceholders 走的路径）：camel 写法命中 kebab 配置。
     * <p>
     * 注：旧链路正则仅接受 {@code \w} 与单个点，kebab 写法在表达式侧本就无法表达（不属本次范围）。
     */
    @Test
    public void resolvePlaceholders_legacyPath_relaxed() {
        AppContext context = ctxWith("demo.jdbc-url", "jdbc:x");

        assertEquals("jdbc:x", context.resolvePlaceholders("${demo.jdbcUrl}"));
        assertEquals("prefix-jdbc:x", context.resolvePlaceholders("prefix-${demo.jdbcUrl}"));
        //缺失键：旧链路置空串，不抛异常
        assertEquals("ab", context.resolvePlaceholders("a${demo.missingUrl}b"));
    }

    /**
     * 普通 Map 的旧 ${} 模板语义不变：键存在但值为 null → 空串（而不是抛异常）
     */
    @Test
    public void legacyTmpl_plainMap_nullValue_unchanged() {
        Map<String, String> model = new HashMap<>();
        model.put("name", null);
        model.put("title", "t");

        assertEquals("", SnelUtil.evalTmpl("${name}", model));
        assertEquals("t", SnelUtil.evalTmpl("${title}", model));
    }
}
