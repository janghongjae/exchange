description = "부하 생성과 성능 측정"

dependencies {
    implementation(project(":engine"))
    implementation(project(":ledger"))
    implementation(project(":trading"))
    implementation(project(":wal"))
    implementation("org.hdrhistogram:HdrHistogram:2.2.2")

    testImplementation(testFixtures(project(":ledger")))
    testImplementation(testFixtures(project(":engine")))
    testRuntimeOnly("org.slf4j:slf4j-simple")
}

// 벤치마크는 느리고 환경에 민감하다. 일반 test 에서 빼고 전용 태스크로 돌린다.
tasks.test {
    useJUnitPlatform {
        excludeTags("benchmark")
    }
}

tasks.register<Test>("benchmark") {
    group = "verification"
    description = "성능 벤치마크를 실행하고 docs/benchmarks.md 를 갱신한다"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("benchmark")
    }
    // 측정 중 JIT 재컴파일·GC 노이즈를 줄인다
    jvmArgs("-Xms2g", "-Xmx2g", "-XX:+AlwaysPreTouch")
    // 결과 문서를 저장소 루트 기준으로 쓴다
    workingDir = rootDir
    testLogging {
        showStandardStreams = true
        events("passed", "failed")
    }
    outputs.upToDateWhen { false }
}
