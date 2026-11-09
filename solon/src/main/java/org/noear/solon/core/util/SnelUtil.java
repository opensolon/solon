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
package org.noear.solon.core.util;

import org.noear.solon.core.aspect.Invocation;
import org.noear.solon.expression.exception.EvaluationException;
import org.noear.solon.expression.snel.SnEL;

import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

/**
 * SnelUtil 表达式工具（为了保持与 TmplUtil 的兼容）
 *
 * @author noear
 * @since 3.6
 */
public class SnelUtil {
    /**
     * 执行模板表达式
     *
     * <pre>{@code
     * new: #{name}_#{order.id}_#{result.type}
     * old: ${name}_${order.id}_${.type}
     * }</pre>
     *
     * @param tmpl 模板
     * @param inv  调用
     */
    public static String evalTmpl(String tmpl, Invocation inv) {
        if (tmpl.indexOf("#{") >= 0) {
            return SnEL.evalTmpl(tmpl, new InvocationContext(inv));
        } else if (tmpl.indexOf("${") >= 0) {
            //兼容旧模式
            return TmplUtil.parse(tmpl, inv);
        } else {
            return tmpl;
        }
    }

    /**
     * 执行模板表达式
     *
     * <pre>{@code
     * new: #{name}_#{order.id}
     * old: ${name}_${order.id}
     * }</pre>
     *
     * @param tmpl  模板（例：#{name}_#{order.id}）
     * @param model 数据模型
     */
    public static String evalTmpl(String tmpl, Map model) {
        if (tmpl.indexOf("#{") >= 0) {
            return SnEL.evalTmpl(tmpl, contextOf(model));
        } else if (tmpl.indexOf("${") >= 0) {
            //兼容旧模式
            if (model instanceof Properties) {
                //Properties 系：检测器也要宽松（物理键可能只有原文一种写法）
                Properties props = (Properties) model;
                return TmplUtil.parse(tmpl, name -> hasRelaxed(props, name), contextOf(model));
            }

            //其它 Map：保持原语义（含 value 为 null 的键）
            return TmplUtil.parse(tmpl, model);
        } else {
            return tmpl;
        }
    }

    /**
     * 执行模板渲染
     */
    public static String render(String tmpl, Map model) {
        if (Assert.isEmpty(tmpl)) {
            return tmpl;
        }

        if (tmpl.indexOf("#{") >= 0) {
            return SnEL.evalTmpl(tmpl, contextOf(model));
        }

        return tmpl;
    }

    /**
     * 执行求值表达式
     */
    public static Object eval(String expr, Map model) {
        return SnEL.eval(expr, contextOf(model));
    }

    /**
     * 键是否存在（旧 ${} 模板链路的检测器）。
     * <p>
     * 宽松命中即存在；否则按物理键兜住非 String 值（{@code put} 进去的对象）。
     */
    private static boolean hasRelaxed(Properties props, String name) {
        if (PropUtil.getPropertyRelaxed(props, name) != null) {
            return true;
        }

        //非 String 值（put 进去的对象）：按物理键判定
        return props.containsKey(name);
    }

    /**
     * 构建表达式取值上下文。
     * <p>
     * {@link Map#get(Object)} 只认物理键；而 {@link Props}/{@link Properties} 系需按
     * kebab-case / camelCase 宽松匹配（自 4.0.4 取消物理双写后，物理键只有原文一种写法）。
     * 故 Properties 系统一按配置口径取值（{@link PropUtil#getPropertyRelaxed}，含裸 Properties
     * 的别名解析），其余 Map 保持原样。
     * <p>
     * 宽松匹配只作用于 String 配置值；以对象形式 put 进去的值，按物理键取（与 4.0.3 及之前一致：
     * 物理双写本就只发生在 setProperty 层）。
     */
    private static Function<String, Object> contextOf(Map model) {
        if (model instanceof Properties) {
            Properties props = (Properties) model;

            return name -> {
                String val = PropUtil.getPropertyRelaxed(props, name);
                if (val != null) {
                    return val;
                }

                //非 String 值（put 进去的对象）：按物理键取
                return props.get(name);
            };
        }

        return model::get;
    }

    static class InvocationContext implements Function<String, Object> {
        private final Invocation inv;

        public InvocationContext(Invocation inv) {
            this.inv = inv;
        }

        @Override
        public Object apply(String key) {
            if (inv.result() != null) {
                if ("result".equals(key)) {
                    return inv.result();
                }
            }

            Object rst = inv.argsAsMap().get(key);

            if (rst == null && inv.argsAsMap().containsKey(key) == false) {
                throw new EvaluationException("Missing tmpl parameter: " + key);
            }

            return rst;
        }
    }
}