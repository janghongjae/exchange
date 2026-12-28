description = "복식부기 원장 — 모든 자금 이동의 단일 진실 공급원"

dependencies {
    implementation("org.springframework:spring-jdbc")

    testImplementation("org.flywaydb:flyway-core")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testImplementation("org.postgresql:postgresql")
    testImplementation("com.zaxxer:HikariCP")
    // Spring Boot BOM 의 Testcontainers 1.21.x 는 docker-java 가 API v1.32 로 협상해
    // Docker Engine 29(최소 API 1.40)에서 400 을 받는다. BOM 을 덮어써 해결한다.
    testImplementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))
    testImplementation("org.testcontainers:postgresql")
    testImplementation("org.testcontainers:junit-jupiter")

    // SLF4J 바인딩이 없으면 Testcontainers 가 실패 원인을 조용히 삼킨다.
    testRuntimeOnly("org.slf4j:slf4j-simple")
}
