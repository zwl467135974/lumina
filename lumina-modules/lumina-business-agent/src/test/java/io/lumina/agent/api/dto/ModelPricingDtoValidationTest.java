package io.lumina.agent.api.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ModelPricingDTO 入参校验
 *
 * <p>固定住注解用对了类型：价格是 BigDecimal，此前标的是只适用于字符串的 {@code @NotBlank}——校验一跑就抛
 * UnexpectedTypeException（找不到能校验 BigDecimal 的 NotBlank 校验器），创建 / 修改定价走不通。
 * 这条校验此前没有任何测试碰到过。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ModelPricingDtoValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static ModelPricingDTO complete() {
        ModelPricingDTO dto = new ModelPricingDTO();
        dto.setProvider("openai");
        dto.setModelName("deepseek-v4.1-flash-1214");
        dto.setInputPrice(new BigDecimal("0.001"));
        dto.setOutputPrice(new BigDecimal("0.002"));
        dto.setCachedPrice(new BigDecimal("0.0001"));
        dto.setCurrency("CNY");
        dto.setIsActive(1);
        return dto;
    }

    private Set<String> violatedPaths(ModelPricingDTO dto) {
        return validator.validate(dto).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }

    @Test
    void aCompletePricingPassesValidation() {
        // 包括没配缓存价的情况：缓存价可为空（为空按输入价计）
        assertThat(violatedPaths(complete())).isEmpty();
        ModelPricingDTO withoutCachePrice = complete();
        withoutCachePrice.setCachedPrice(null);
        assertThat(violatedPaths(withoutCachePrice)).isEmpty();
    }

    @Test
    void missingPricesAreReportedInsteadOfBlowingUp() {
        ModelPricingDTO dto = complete();
        dto.setInputPrice(null);
        dto.setOutputPrice(null);

        assertThat(violatedPaths(dto)).containsExactlyInAnyOrder("inputPrice", "outputPrice");
    }

    @Test
    void negativePricesIncludingTheCachePriceAreRejected() {
        ModelPricingDTO dto = complete();
        dto.setInputPrice(new BigDecimal("-0.001"));
        dto.setOutputPrice(new BigDecimal("-1"));
        dto.setCachedPrice(new BigDecimal("-0.0001"));

        assertThat(violatedPaths(dto)).containsExactlyInAnyOrder("inputPrice", "outputPrice", "cachedPrice");
    }

    @Test
    void blankIdentityIsRejected() {
        ModelPricingDTO dto = complete();
        dto.setProvider(" ");
        dto.setModelName("");

        assertThat(violatedPaths(dto)).containsExactlyInAnyOrder("provider", "modelName");
    }
}
