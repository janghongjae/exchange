plugins {
    `java-test-fixtures`
}

description = "복식부기 원장 — 모든 자금 이동의 단일 진실 공급원"

val springBootBom = "org.springframework.boot:spring-boot-dependencies:3.5.3"
val testcontainersBom = "org.testcontainers:testcontainers-bom:2.0.5"

dependencies {
    implementation("org.springframework:spring-jdbc")

    // 다른 모듈의 통합 테스트도 같은 PostgreSQL 컨테이너를 쓰도록 테스트 기반을 공개한다.
    testFixturesApi(platform(springBootBom))
    // Spring Boot BOM 의 Testcontainers 1.21.x 는 docker-java 가 API v1.32 로 협상해
    // Docker Engine 29(최소 API 1.40)에서 400 을 받는다. BOM 을 덮어써 해결한다.
    testFixturesApi(platform(testcontainersBom))
    testFixturesApi("org.testcontainers:postgresql")
    testFixturesApi("com.zaxxer:HikariCP")
    testFixturesApi("org.flywaydb:flyway-core")
    testFixturesRuntimeOnly("org.flywaydb:flyway-database-postgresql")
    testFixturesRuntimeOnly("org.postgresql:postgresql")

    testImplementation(testFixtures(project(":ledger")))
    testImplementation("org.testcontainers:junit-jupiter")
    testRuntimeOnly("org.slf4j:slf4j-simple")
}
