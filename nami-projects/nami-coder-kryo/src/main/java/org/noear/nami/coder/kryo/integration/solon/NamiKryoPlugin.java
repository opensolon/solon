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
package org.noear.nami.coder.kryo.integration.solon;

import org.noear.nami.NamiManager;
import org.noear.nami.coder.kryo.KryoClassFilter;
import org.noear.nami.coder.kryo.KryoDecoder;
import org.noear.nami.coder.kryo.KryoEncoder;
import org.noear.solon.Solon;
import org.noear.solon.Utils;
import org.noear.solon.core.AppContext;
import org.noear.solon.core.Plugin;
import org.noear.solon.core.Props;

/**
 * @author noear
 * @since 3.0
 */
public class NamiKryoPlugin implements Plugin {

    static final String CFG_ALLOW = "solon.nami.kryo.allow";
    static final String CFG_DENY = "solon.nami.kryo.deny";
    static final String CFG_UNRESTRICTED = "solon.nami.kryo.unrestricted";

    @Override
    public void start(AppContext context) throws Throwable {
        // 解码的是远端服务返回的响应体，按类名白名单控制；业务自己的类型由应用放行
        applyConfig(KryoDecoder.instance.classFilter(), Solon.cfg());

        NamiManager.reg(KryoDecoder.instance);
        NamiManager.reg(KryoEncoder.instance);
    }

    /**
     * 应用配置（与 solon.serialization.kryo 的配置方式一致）：
     *
     * solon.nami.kryo.allow: 追加放行规则，逗号分隔，如 "com.yourapp.model., com.yourapp.common."
     * solon.nami.kryo.deny: 追加拒绝规则，逗号分隔（优先于放行规则）
     * solon.nami.kryo.unrestricted: 为 true 时不做类限制（拒绝规则仍然生效）
     */
    static void applyConfig(KryoClassFilter filter, Props cfg) {
        if (filter == null || cfg == null) {
            return;
        }

        String allow = cfg.get(CFG_ALLOW);
        if (Utils.isNotEmpty(allow)) {
            for (String s : allow.split(",")) {
                filter.allow(s.trim());
            }
        }
        String deny = cfg.get(CFG_DENY);
        if (Utils.isNotEmpty(deny)) {
            for (String s : deny.split(",")) {
                filter.deny(s.trim());
            }
        }
        if ("true".equalsIgnoreCase(cfg.get(CFG_UNRESTRICTED))) {
            filter.allowAll(true);
        }
    }
}
