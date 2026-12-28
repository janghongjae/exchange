/**
 * 매칭 엔진 (W2 구현 예정).
 * <p>
 * 설계 제약 — 구현을 시작하기 전에 못 박아 둔다.
 * <ul>
 *   <li>심볼당 단일 스레드. 락을 쓰지 않고 동시성 문제를 설계로 제거한다.</li>
 *   <li><b>결정론</b>: 엔진 내부에서 {@code System.currentTimeMillis()}, 난수, UUID 생성을 금지한다.
 *       시각과 식별자는 전부 입력 명령에 실려 들어온다. 그래야 WAL replay 가 동일한 결과를 낸다.</li>
 *   <li>수량·가격은 {@code long} 스케일드 정수. {@code BigDecimal} 은 원장·API 경계에서만 쓴다.</li>
 *   <li>이 모듈은 어떤 프레임워크에도 의존하지 않는다.</li>
 * </ul>
 */
package com.exchange.engine;
