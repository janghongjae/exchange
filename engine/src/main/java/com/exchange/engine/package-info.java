/**
 * 매칭 엔진.
 * <p>
 * 진입점은 {@link com.exchange.engine.MatchingEngine} 하나다.
 * {@link com.exchange.engine.Command} 를 받아 {@link com.exchange.engine.EngineEvent} 를 돌려주는 것이 전부이며,
 * 로그도 I/O 도 없다.
 * <p>
 * 지켜야 하는 설계 제약 — 깨면 상위 계층의 보장이 같이 무너진다.
 * <ul>
 *   <li>심볼당 단일 스레드. 락을 쓰지 않고 동시성 문제를 설계로 제거한다.</li>
 *   <li><b>결정론</b>: 엔진 내부에서 {@code System.currentTimeMillis()}, 난수, UUID 생성을 금지한다.
 *       시각과 식별자는 전부 입력 명령에 실려 들어온다.
 *       W4 의 WAL 재생 복구가 이 성질에 의존하며,
 *       {@code EngineDeterminismTest} 가 이를 깨는 변경을 막는다.</li>
 *   <li>수량·가격은 {@code long} 스케일드 정수. {@code BigDecimal} 은 원장·API 경계에서만 쓴다.</li>
 *   <li>이 모듈은 어떤 프레임워크에도 의존하지 않는다.</li>
 * </ul>
 */
package com.exchange.engine;
