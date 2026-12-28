package com.exchange.engine;

/**
 * 호가창 한 가격대의 변화. 실시간 피드가 내보내는 단위다.
 * <p>
 * 바뀐 가격대의 <b>최종 상태</b>를 담는다. "얼마가 늘었다/줄었다"가 아니라 "지금 얼마다"이다.
 * 증감으로 보내면 구독자가 하나라도 놓치는 순간 영원히 어긋나지만,
 * 최종 상태로 보내면 같은 델타를 두 번 적용해도 결과가 같다.
 *
 * @param quantity 그 가격대의 총 잔량. <b>0 이면 가격대가 사라졌다는 뜻</b>이다.
 */
public record BookChange(Side side, long price, long quantity, int orderCount) {

    public static BookChange removed(Side side, long price) {
        return new BookChange(side, price, 0L, 0);
    }

    public boolean isRemoval() {
        return quantity == 0;
    }
}
