package com.exchange.wal;

import com.exchange.engine.EngineSnapshot;
import com.exchange.engine.Side;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 엔진 스냅샷의 이진 표현. */
public final class SnapshotCodec {

    static final byte VERSION = 1;

    private SnapshotCodec() {
    }

    public static byte[] encode(EngineSnapshot snapshot) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeUTF(snapshot.symbolId());
            out.writeLong(snapshot.lastSequence());
            out.writeLong(snapshot.nextTradeId());
            out.writeInt(snapshot.orders().size());
            for (EngineSnapshot.RestingOrderState order : snapshot.orders()) {
                out.writeLong(order.orderId());
                out.writeUTF(order.clientOrderId());
                out.writeUTF(order.userId());
                out.writeByte(order.side() == Side.BUY ? 1 : 2);
                out.writeLong(order.price());
                out.writeLong(order.quantity());
                out.writeLong(order.remaining());
                out.writeLong(order.sequence());
            }
        } catch (IOException e) {
            throw new WalException("스냅샷 직렬화에 실패했습니다", e);
        }
        return bytes.toByteArray();
    }

    public static EngineSnapshot decode(byte[] payload) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            byte version = in.readByte();
            if (version != VERSION) {
                throw new WalException("지원하지 않는 스냅샷 버전입니다: " + version);
            }
            String symbolId = in.readUTF();
            long lastSequence = in.readLong();
            long nextTradeId = in.readLong();
            int count = in.readInt();

            List<EngineSnapshot.RestingOrderState> orders = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                orders.add(new EngineSnapshot.RestingOrderState(
                        in.readLong(), in.readUTF(), in.readUTF(),
                        in.readByte() == 1 ? Side.BUY : Side.SELL,
                        in.readLong(), in.readLong(), in.readLong(), in.readLong()));
            }
            return new EngineSnapshot(symbolId, lastSequence, nextTradeId, orders);
        } catch (IOException e) {
            throw new WalException("스냅샷 역직렬화에 실패했습니다", e);
        }
    }
}
