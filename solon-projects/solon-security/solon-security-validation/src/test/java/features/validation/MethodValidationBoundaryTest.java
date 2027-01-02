package features.validation;

import org.junit.jupiter.api.Test;
import org.noear.solon.validation.ValidUtils;
import org.noear.solon.validation.ValidatorException;
import org.noear.solon.validation.annotation.AssertFalse;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 边界测试：验证方法级校验的筛选条件仅为“无参”，
 * 不限定 getter 命名或返回值类型。
 */
public class MethodValidationBoundaryTest {

    public static class NonGetterEntity {
        @AssertFalse
        public boolean flag() {
            return true;
        }
    }

    @Test
    public void nonGetterNoArgMethod_shouldBeValidated() {
        NonGetterEntity entity = new NonGetterEntity();
        assertThrows(ValidatorException.class, () -> ValidUtils.validateEntity(entity));
    }
}