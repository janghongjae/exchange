package com.exchange.wal;

import com.exchange.engine.Command;
import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * 명령을 바이트로 바꾼다.
 * <p>
 * JSON 이 아니라 직접 짠 이진 형식을 쓴다. 이유는 셋이다.
 * <ul>
 *   <li>WAL 쓰기는 주문 경로의 지연에 직접 들어간다. 직렬화에 쓸 시간이 없다.</li>
 *   <li>WAL 은 기록 포맷이 곧 호환성 계약이다. 라이브러리가 필드 순서를 바꾸면 과거 로그를 못 읽는다.</li>
 *   <li>엔진 모듈이 어떤 외부 의존성도 갖지 않게 유지한다.</li>
 * </ul>
 * enum 은 {@code ordinal()} 이 아니라 <b>명시적 코드값</b>으로 적는다.
 * ordinal 을 쓰면 enum 에 값을 하나 추가하는 순간 과거 로그의 의미가 바뀐다.
 */
public final class CommandCodec {

    static final byte VERSION = 1;

    private static final byte TYPE_PLACE = 1;
    private static final byte TYPE_CANCEL = 2;

    private CommandCodec() {
    }

    public static byte[] encode(Command command) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(96);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            switch (command) {
                case Command.PlaceOrder place -> {
                    out.writeByte(TYPE_PLACE);
                    out.writeLong(place.sequence());
                    out.writeLong(place.timestamp());
                    out.writeLong(place.orderId());
                    out.writeUTF(place.clientOrderId());
                    out.writeUTF(place.userId());
                    out.writeByte(sideCode(place.side()));
                    out.writeByte(typeCode(place.type()));
                    out.writeByte(timeInForceCode(place.timeInForce()));
                    out.writeLong(place.price());
                    out.writeLong(place.quantity());
                }
                case Command.CancelOrder cancel -> {
                    out.writeByte(TYPE_CANCEL);
                    out.writeLong(cancel.sequence());
                    out.writeLong(cancel.timestamp());
                    out.writeLong(cancel.orderId());
                    out.writeUTF(cancel.userId());
                }
            }
        } catch (IOException e) {
            throw new WalException("명령 직렬화에 실패했습니다", e);
        }
        return bytes.toByteArray();
    }

    public static Command decode(byte[] payload) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            byte version = in.readByte();
            if (version != VERSION) {
                throw new WalException("지원하지 않는 WAL 레코드 버전입니다: " + version);
            }
            byte type = in.readByte();
            return switch (type) {
                case TYPE_PLACE -> new Command.PlaceOrder(
                        in.readLong(), in.readLong(), in.readLong(),
                        in.readUTF(), in.readUTF(),
                        side(in.readByte()), orderType(in.readByte()), timeInForce(in.readByte()),
                        in.readLong(), in.readLong());
                case TYPE_CANCEL -> new Command.CancelOrder(
                        in.readLong(), in.readLong(), in.readLong(), in.readUTF());
                default -> throw new WalException("알 수 없는 명령 유형입니다: " + type);
            };
        } catch (IOException e) {
            throw new WalException("명령 역직렬화에 실패했습니다", e);
        }
    }

    private static byte sideCode(Side side) {
        return switch (side) {
            case BUY -> 1;
            case SELL -> 2;
        };
    }

    private static Side side(byte code) {
        return switch (code) {
            case 1 -> Side.BUY;
            case 2 -> Side.SELL;
            default -> throw new WalException("알 수 없는 주문 방향입니다: " + code);
        };
    }

    private static byte typeCode(OrderType type) {
        return switch (type) {
            case LIMIT -> 1;
            case MARKET -> 2;
        };
    }

    private static OrderType orderType(byte code) {
        return switch (code) {
            case 1 -> OrderType.LIMIT;
            case 2 -> OrderType.MARKET;
            default -> throw new WalException("알 수 없는 주문 유형입니다: " + code);
        };
    }

    private static byte timeInForceCode(TimeInForce tif) {
        return switch (tif) {
            case GTC -> 1;
            case IOC -> 2;
            case FOK -> 3;
        };
    }

    private static TimeInForce timeInForce(byte code) {
        return switch (code) {
            case 1 -> TimeInForce.GTC;
            case 2 -> TimeInForce.IOC;
            case 3 -> TimeInForce.FOK;
            default -> throw new WalException("알 수 없는 유효 조건입니다: " + code);
        };
    }
}
