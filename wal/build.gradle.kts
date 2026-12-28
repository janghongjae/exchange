description = "WAL 과 스냅샷 — 엔진 상태를 디스크에 남기고 되살린다"

dependencies {
    // 엔진의 명령·스냅샷 타입만 안다. 프레임워크도 DB 도 모른다.
    implementation(project(":engine"))

    // 무작위 명령 스트림으로 복구 등가성을 검증한다.
    testImplementation(testFixtures(project(":engine")))
}
