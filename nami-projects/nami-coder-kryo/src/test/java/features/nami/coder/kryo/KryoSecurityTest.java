package features.nami.coder.kryo;

import com.esotericsoftware.kryo.KryoException;
import org.junit.jupiter.api.Test;
import org.noear.nami.Result;
import org.noear.nami.coder.kryo.KryoClassFilter;
import org.noear.nami.coder.kryo.KryoDecoder;
import org.noear.nami.coder.kryo.KryoEncoder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kryo 反序列化类过滤与安全性测试
 *
 * Nami 解码的是远端服务返回的响应体，属于不可信数据；默认只允许白名单里的类被实例化。
 */
public class KryoSecurityTest {

    /**
     * 白名单之外的业务类。构造时计数，用来证明“被拒绝”时连实例化都没有发生
     */
    public static class UserDto {
        public static int constructed = 0;

        private long id;
        private String name;
        private List<String> tags;

        public UserDto() {
            constructed++;
        }

        public UserDto(long id, String name, List<String> tags) {
            constructed++;
            this.id = id;
            this.name = name;
            this.tags = tags;
        }

        public long getId() {
            return id;
        }

        public void setId(long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public List<String> getTags() {
            return tags;
        }

        public void setTags(List<String> tags) {
            this.tags = tags;
        }
    }

    /**
     * 用 Nami 客户端自己的编码器生成响应体（与服务端的写法一致：writeClassAndObject）
     */
    private static byte[] bodyOf(Object obj) {
        return KryoEncoder.instance.encode(obj);
    }

    /**
     * 相当于远端服务返回了这个响应体；type 是接口上声明的返回类型
     */
    private static <T> T decode(KryoDecoder decoder, Object obj, Class<T> type) {
        return decoder.decode(new Result(200, bodyOf(obj)), type);
    }

    @Test
    public void unallowedClassRejectedByDefault() {
        KryoDecoder decoder = new KryoDecoder();

        // 没有任何配置时，白名单之外的业务类直接拒绝
        byte[] body = bodyOf(new UserDto(1, "noear", null));
        int before = UserDto.constructed;
        assertThrows(KryoException.class, () -> decoder.decode(new Result(200, body), UserDto.class));

        // 拒绝发生在类名解析阶段：类没有被实例化
        assertEquals(before, UserDto.constructed);
    }

    @Test
    public void unallowedNestedClassRejected() {
        KryoDecoder decoder = new KryoDecoder();

        // 外层是白名单里的 JDK 集合，元素是白名单之外的类：同样拒绝
        List<Object> list = new ArrayList<>(Arrays.asList("ok", new UserDto(2, "nested", null)));
        byte[] body = bodyOf(list);
        int before = UserDto.constructed;

        assertThrows(KryoException.class, () -> decoder.decode(new Result(200, body), List.class));
        assertEquals(before, UserDto.constructed);
    }

    @Test
    public void allowedClassSuccess() {
        KryoDecoder decoder = new KryoDecoder();

        // 业务类由应用自己放行（配置 solon.nami.kryo.allow，或代码）
        decoder.classFilter().allow("features.nami.coder.kryo.");

        UserDto dto = new UserDto(100, "noear", Arrays.asList("a", "b"));
        UserDto rst = decode(decoder, dto, UserDto.class);

        assertNotNull(rst);
        assertEquals(dto.getId(), rst.getId());
        assertEquals(dto.getName(), rst.getName());
        assertEquals(dto.getTags(), rst.getTags());
    }

    @Test
    public void defaultAllowedJdkClassesSuccess() {
        KryoDecoder decoder = new KryoDecoder();

        // 只含 JDK 基础类型的响应，不需要任何配置
        Map<String, Object> map = new HashMap<>();
        map.put("key", "value");
        map.put("time", new Date(1673861993477L));
        map.put("amount", new BigDecimal("1.5"));
        map.put("list", Arrays.asList("a", "b"));
        map.put("null", null);

        Object obj = decode(decoder, map, Map.class);
        assertTrue(obj instanceof Map);

        Map<?, ?> rst = (Map<?, ?>) obj;
        assertEquals("value", rst.get("key"));
        assertEquals(new Date(1673861993477L), rst.get("time"));
        assertEquals(new BigDecimal("1.5"), rst.get("amount"));
        assertEquals(Arrays.asList("a", "b"), rst.get("list"));
        assertTrue(rst.containsKey("null"));

        assertEquals("hello", decode(decoder, "hello", String.class));

        // 空响应体：保持原有行为
        assertNull(decoder.decode(new Result(200, new byte[0]), String.class));
    }

    @Test
    public void unrestrictedModeAllowsAll() {
        KryoDecoder decoder = new KryoDecoder();

        // 显式关闭类限制（仅在完全可信的内网环境使用）
        decoder.classFilter().allowAll(true);

        UserDto dto = new UserDto(300, "unrestricted", null);
        Object obj = decode(decoder, dto, Object.class);

        assertTrue(obj instanceof UserDto);
        assertEquals("unrestricted", ((UserDto) obj).getName());
    }

    @Test
    public void knownGadgetRootsDenied() {
        KryoClassFilter filter = KryoClassFilter.defaults();
        assertFalse(filter.isAllowed("sun.print.PrintServiceLookupProvider"));
        assertFalse(filter.isAllowed("java.lang.Runtime"));
        assertFalse(filter.isAllowed("java.lang.ProcessBuilder"));
        assertFalse(filter.isAllowed("javax.management.BadAttributeValueExpException"));
        assertFalse(filter.isAllowed("javax.naming.InitialContext"));
        assertFalse(filter.isAllowed("com.sun.rowset.JdbcRowSetImpl"));

        // 数组按元素类判断
        assertFalse(filter.isAllowed("[Lsun.print.PrintServiceLookupProvider;"));

        // 放行全部时，拒绝规则仍然生效
        assertTrue(KryoClassFilter.unrestricted().isAllowAll());
        assertFalse(KryoClassFilter.unrestricted().deny("java.lang.Runtime").isAllowed("java.lang.Runtime"));
    }
}
