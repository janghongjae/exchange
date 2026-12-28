package com.exchange.simulator;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DB 왕복 횟수를 세는 {@link DataSource} 래퍼.
 * <p>
 * "주문 하나에 DB 를 몇 번 왕복하는가"는 지연을 설명하는 가장 직접적인 숫자다.
 * 프로파일러 없이도 구조적 비용을 드러낼 수 있어서, 최적화할 곳을 고르는 근거가 된다.
 * <p>
 * 동적 프록시로 {@code Connection} 과 {@code Statement} 를 감싸 실행 계열 메서드만 센다.
 * 측정에만 쓰는 도구이므로 운영 코드에는 들어가지 않는다.
 */
final class CountingDataSource {

    private static final Set<String> EXECUTIONS =
            Set.of("execute", "executeQuery", "executeUpdate", "executeLargeUpdate", "executeBatch");

    private final AtomicLong roundTrips = new AtomicLong();
    private final AtomicLong connections = new AtomicLong();
    private final DataSource delegate;

    CountingDataSource(DataSource delegate) {
        this.delegate = delegate;
    }

    DataSource dataSource() {
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[] { DataSource.class },
                (proxy, method, args) -> {
                    Object result = invoke(delegate, method, args);
                    if (result instanceof Connection connection) {
                        connections.incrementAndGet();
                        return wrapConnection(connection);
                    }
                    return result;
                });
    }

    private Connection wrapConnection(Connection connection) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
                (proxy, method, args) -> {
                    Object result = invoke(connection, method, args);
                    if (result instanceof PreparedStatement statement) {
                        return wrapStatement(statement, PreparedStatement.class);
                    }
                    if (result instanceof Statement statement) {
                        return wrapStatement(statement, Statement.class);
                    }
                    return result;
                });
    }

    private Object wrapStatement(Statement statement, Class<?> type) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    if (EXECUTIONS.contains(method.getName())) {
                        roundTrips.incrementAndGet();
                    }
                    return invoke(statement, method, args);
                });
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    void reset() {
        roundTrips.set(0);
        connections.set(0);
    }

    long roundTrips() {
        return roundTrips.get();
    }

    long connectionsBorrowed() {
        return connections.get();
    }
}
