package io.lumina.gateway.client;

import io.lumina.common.constant.Constants;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ApiTokenValidationClient 单元测试
 *
 * <p>校验调用是网关直接发给 base 的，不经过网关的过滤器链：base 开启网关信任校验后，
 * 这条调用必须自己带上内部令牌，否则所有 API Token 都会被按"无效"处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ApiTokenValidationClientTest {

    private static final String BASE_URL = "http://lumina-business-base";

    private ApiTokenValidationClient client(String gatewayToken, AtomicReference<HttpHeaders> captured) {
        WebClient.Builder builder = WebClient.builder()
                .baseUrl(BASE_URL)
                .exchangeFunction(request -> {
                    captured.set(request.headers());
                    return Mono.just(ClientResponse.create(HttpStatus.OK)
                            .header(HttpHeaders.CONTENT_TYPE, "application/json")
                            .body("{\"code\":200,\"data\":{\"userId\":7,\"scopes\":\"agent:execute\"}}")
                            .build());
                });
        return new ApiTokenValidationClient(builder, BASE_URL, gatewayToken);
    }

    @Test
    void validationCallCarriesTheGatewayTokenWhenConfigured() {
        AtomicReference<HttpHeaders> captured = new AtomicReference<>();

        ApiTokenUser user = client("s3cret", captured).validate("sk-abc").block();

        assertThat(captured.get().getFirst(Constants.GATEWAY_TOKEN_HEADER)).isEqualTo("s3cret");
        assertThat(user.getUserId()).isEqualTo(7L);
        assertThat(user.getScopes()).isEqualTo("agent:execute");
    }

    @Test
    void noTokenHeaderWhenTrustIsNotConfigured() {
        AtomicReference<HttpHeaders> captured = new AtomicReference<>();

        client("", captured).validate("sk-abc").block();

        assertThat(captured.get().getFirst(Constants.GATEWAY_TOKEN_HEADER)).isNull();
    }
}
