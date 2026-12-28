plugins {
    `java-test-fixtures`
}

description = "매칭 엔진 — 프레임워크 의존성 없는 순수 Java 모듈로 유지한다"

dependencies {
    // 본체는 의도적으로 비어 있다. 이 모듈은 Spring 을 포함한 어떤 프레임워크에도 의존하지 않는다.
    // 도메인 로직을 JVM 기동 없이 밀리초 단위로 테스트할 수 있게 하는 것이 목적이다.

    // 무작위 명령 스트림 생성기는 wal·trading 모듈의 테스트도 함께 쓴다.
    testFixturesImplementation(project(":engine"))
}
