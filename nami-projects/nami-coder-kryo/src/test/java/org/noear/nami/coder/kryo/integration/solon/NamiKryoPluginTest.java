package org.noear.nami.coder.kryo.integration.solon;

import org.junit.jupiter.api.Test;
import org.noear.nami.coder.kryo.KryoClassFilter;
import org.noear.solon.core.Props;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置项生效测试：solon.nami.kryo.allow / deny / unrestricted
 */
public class NamiKryoPluginTest {

    @Test
    public void allowAndDenyPatternsApplied() {
        KryoClassFilter filter = KryoClassFilter.defaults();

        Props cfg = new Props();
        cfg.put("solon.nami.kryo.allow", "com.yourapp.model., com.yourapp.common.UserDto");
        cfg.put("solon.nami.kryo.deny", "com.yourapp.model.Secret");
        NamiKryoPlugin.applyConfig(filter, cfg);

        // 以 "." 结尾：包前缀，含子包
        assertTrue(filter.isAllowed("com.yourapp.model.UserModel"));
        assertTrue(filter.isAllowed("com.yourapp.model.sub.OrderModel"));
        // 不以 "." 结尾：只匹配这一个类及其内部类
        assertTrue(filter.isAllowed("com.yourapp.common.UserDto"));
        assertTrue(filter.isAllowed("com.yourapp.common.UserDto$Inner"));
        assertFalse(filter.isAllowed("com.yourapp.common.UserDto2"));
        assertFalse(filter.isAllowed("com.yourapp.common.OtherDto"));
        // 没放行的包仍然拒绝
        assertFalse(filter.isAllowed("com.yourapp.other.UserModel"));
        // 拒绝规则优先
        assertFalse(filter.isAllowed("com.yourapp.model.Secret"));
        // 默认规则不受影响
        assertTrue(filter.isAllowed("java.lang.String"));
        assertFalse(filter.isAllowed("java.lang.Runtime"));
        assertFalse(filter.isAllowAll());
    }

    @Test
    public void noConfigKeepsDefaults() {
        KryoClassFilter filter = KryoClassFilter.defaults();

        NamiKryoPlugin.applyConfig(filter, new Props());

        assertFalse(filter.isAllowAll());
        assertFalse(filter.isAllowed("com.yourapp.model.UserModel"));
    }

    @Test
    public void unrestrictedConfigApplied() {
        KryoClassFilter filter = KryoClassFilter.defaults();

        Props cfg = new Props();
        cfg.put("solon.nami.kryo.unrestricted", "TRUE");
        NamiKryoPlugin.applyConfig(filter, cfg);

        assertTrue(filter.isAllowAll());
        assertTrue(filter.isAllowed("com.yourapp.model.UserModel"));
    }

    @Test
    public void nullArgumentsIgnored() {
        // 应用外部直接使用解码器时没有 Solon 配置：不报错，保持默认规则
        KryoClassFilter filter = KryoClassFilter.defaults();

        NamiKryoPlugin.applyConfig(null, new Props());
        NamiKryoPlugin.applyConfig(filter, null);

        assertFalse(filter.isAllowAll());
    }
}
