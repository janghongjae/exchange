package com.exchange.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code /swagger-ui.html} 에 띄울 설명.
 * <p>
 * 정본 문서는 {@code docs/api.md} 다. 여기는 실행 중에 직접 호출해 보는 용도이므로
 * 컨트롤러마다 애너테이션을 달아 설명을 중복해 두지 않았다.
 */
@Configuration
public class OpenApiConfiguration {

    @Bean
    public OpenAPI exchangeOpenApi() {
        return new OpenAPI().info(new Info()
                .title("exchange API")
                .version("0.1.0")
                .description("""
                        모의 거래소 API.

                        - 사용자 식별은 `X-User-Id` 헤더로 한다. 인증·인가는 구현 범위 밖이다.
                        - 수량·가격은 스케일드 정수다. KRW-BTC 기준 1 BTC = `100000000`, 1억 원 = `100000000`.
                        - 같은 `clientOrderId` 로 다시 보내면 주문이 복제되지 않고 `replay: true` 가 돌아온다.
                        - 자세한 설명과 오류 코드는 저장소의 docs/api.md 에 있다."""));
    }
}
