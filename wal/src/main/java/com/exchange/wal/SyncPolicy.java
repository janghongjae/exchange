package com.exchange.wal;

/**
 * WAL 레코드를 디스크에 강제로 내리는 시점.
 * <p>
 * {@code fsync} 는 공짜가 아니다. NVMe SSD 에서도 수십~수백 마이크로초가 들고,
 * 그 시간은 주문 응답 지연에 그대로 더해진다.
 */
public enum SyncPolicy {

    /**
     * 레코드마다 {@code fsync}. 프로세스가 죽든 OS 가 죽든 기록된 주문은 살아남는다.
     * 돈을 다루는 시스템의 기본값이다.
     */
    ALWAYS,

    /**
     * OS 페이지 캐시에만 쓴다. 프로세스 죽음에는 견디지만 <b>OS·전원 장애에는 최근 기록을 잃는다</b>.
     * 성능 측정과 테스트용이다.
     */
    NEVER
}
