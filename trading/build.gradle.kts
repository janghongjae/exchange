description = "엔진과 원장을 잇는 주문 처리 계층"

dependencies {
    implementation(project(":engine"))
    implementation(project(":ledger"))
    implementation("org.springframework:spring-jdbc")

    // 원장 모듈이 공개한 PostgreSQL 테스트 기반을 그대로 쓴다.
    testImplementation(testFixtures(project(":ledger")))
    testRuntimeOnly("org.slf4j:slf4j-simple")
}
