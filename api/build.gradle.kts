plugins {
    id("org.springframework.boot") version "3.5.3"
}

description = "REST API — 주문 접수·조회, 호가 조회, 잔고 조회"

dependencies {
    implementation(project(":engine"))
    implementation(project(":ledger"))
    implementation(project(":trading"))
    implementation(project(":wal"))

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    // /swagger-ui.html 과 /v3/api-docs 를 띄운다. 2.x 계열이 Spring Boot 3 용이다 —
    // 3.x 는 Boot 4 용이라 RestTemplateBuilder 를 찾지 못한다. 정본 문서는 docs/api.md 다.
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.10.3")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":ledger")))
}
