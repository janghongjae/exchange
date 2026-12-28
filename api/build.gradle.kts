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
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":ledger")))
}
