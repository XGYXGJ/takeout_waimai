package com.waimai.common.cache;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 进程内超轻量 L1 热点缓存 + Redis/MQ 快速断路器（零额外依赖，微秒级命中，支持写后按前缀精准失效与事务提交后失效）。
 */
@Component
public class HotCache {

    private static final int MAX_ENTRIES = 4096;

    private record Entry(Object value, long expireAtMs) {}

    private final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>(256);

    /** Redis 离线期间 DB 库存发生过变动的 dishId，待 Redis 恢复时优先删除旧库存键令其从 DB 重载 */
    private static final Set<Long> DIRTY_STOCK_DISHES = ConcurrentHashMap.newKeySet();

    @SuppressWarnings("unchecked")
    public <T> T get(String key) {
        if (key == null) return null;
        Entry hit = store.get(key);
        if (hit == null) return null;
        if (hit.expireAtMs > System.currentTimeMillis()) {
            return (T) hit.value;
        }
        store.remove(key, hit);
        return null;
    }

    public <T> void put(String key, T value, long ttlMs) {
        if (key == null || value == null || ttlMs <= 0) return;
        long now = System.currentTimeMillis();
        if (store.size() >= MAX_ENTRIES) {
            store.entrySet().removeIf(e -> e.getValue().expireAtMs <= now);
            if (store.size() >= MAX_ENTRIES) store.clear();
        }
        store.put(key, new Entry(value, now + ttlMs));
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrLoad(String key, long ttlMs, Supplier<T> loader) {
        if (key == null || ttlMs <= 0) return loader.get();
        T hit = get(key);
        if (hit != null) return hit;
        T val = loader.get();
        if (val != null) put(key, val, ttlMs);
        return val;
    }

    public void evict(String key) {
        if (key != null) store.remove(key);
    }

    public void evictPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) return;
        store.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** 事务提交后再失效精准键（无活跃事务则立即失效），避免未提交前被并发读重新灌回旧快照 */
    public void evictAfterCommit(String... keys) {
        if (keys == null || keys.length == 0) return;
        Runnable task = () -> {
            for (String k : keys) evict(k);
        };
        runAfterCommitOrNow(task);
    }

    /** 事务提交后再按前缀批量失效（无活跃事务则立即失效） */
    public void evictPrefixAfterCommit(String... prefixes) {
        if (prefixes == null || prefixes.length == 0) return;
        Runnable task = () -> {
            for (String p : prefixes) evictPrefix(p);
        };
        runAfterCommitOrNow(task);
    }

    private void runAfterCommitOrNow(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    public void clearAll() {
        store.clear();
    }

    public static void markStockDirty(Long dishId) {
        if (dishId == null) return;
        if (DIRTY_STOCK_DISHES.size() >= MAX_ENTRIES) {
            DIRTY_STOCK_DISHES.clear();
        }
        DIRTY_STOCK_DISHES.add(dishId);
    }

    public static boolean consumeStockDirty(Long dishId) {
        return dishId != null && DIRTY_STOCK_DISHES.remove(dishId);
    }

    public static void clearDirtyStocks() {
        DIRTY_STOCK_DISHES.clear();
    }

    /**
     * Redis 轻量快速断路器：连接异常后短熔断 15 秒，避免 Redis 离线时每次请求傻等 TCP 超时拖垮全站吞吐；
     * 15 秒后采用 CAS 单探针（2 秒租约）仅放行一次探测请求，防半开雪崩，Redis 恢复即刻自动闭合。
     */
    public static final class RedisCircuit {
        private static final long COOLDOWN_MS = 15_000L;
        private static final long HALF_OPEN_LEASE_MS = 2_000L;
        private static final AtomicLong openUntilMs = new AtomicLong(0L);

        private RedisCircuit() {}

        public static boolean isOpen() {
            long until = openUntilMs.get();
            if (until == 0L) return false;
            long now = System.currentTimeMillis();
            if (now < until) return true;
            return !openUntilMs.compareAndSet(until, now + HALF_OPEN_LEASE_MS);
        }

        public static boolean isConnectionFailure(Throwable t) {
            for (Throwable cur = t; cur != null; cur = cur.getCause()) {
                String name = cur.getClass().getName();
                if (name.contains("RedisConnection")
                        || name.contains("RedisCommandTimeout")
                        || name.contains("QueryTimeout")
                        || name.contains("PoolException")
                        || name.contains("ConnectException")
                        || name.contains("ConnectTimeoutException")
                        || name.contains("SocketTimeoutException")
                        || name.contains("UnknownHostException")) {
                    return true;
                }
            }
            return false;
        }

        public static void recordFailure(Throwable t) {
            if (isConnectionFailure(t)) {
                openUntilMs.set(System.currentTimeMillis() + COOLDOWN_MS);
            }
        }

        public static void tripNow() {
            openUntilMs.set(System.currentTimeMillis() + COOLDOWN_MS);
        }

        public static void recordSuccess() {
            if (openUntilMs.get() != 0L) openUntilMs.set(0L);
        }

        public static void reset() {
            openUntilMs.set(0L);
        }
    }

    /** RabbitMQ 发送侧轻量断路器：离线时跳过阻塞发送（订单超时取消由定时任务兜底） */
    public static final class MqCircuit {
        private static final long COOLDOWN_MS = 15_000L;
        private static final long HALF_OPEN_LEASE_MS = 2_000L;
        private static final AtomicLong openUntilMs = new AtomicLong(0L);

        private MqCircuit() {}

        public static boolean isOpen() {
            long until = openUntilMs.get();
            if (until == 0L) return false;
            long now = System.currentTimeMillis();
            if (now < until) return true;
            return !openUntilMs.compareAndSet(until, now + HALF_OPEN_LEASE_MS);
        }

        public static void recordFailure(Throwable t) {
            for (Throwable cur = t; cur != null; cur = cur.getCause()) {
                String name = cur.getClass().getName();
                if (name.contains("AmqpConnect") || name.contains("AmqpIO")
                        || name.contains("ConnectException") || name.contains("ConnectTimeoutException")
                        || name.contains("SocketTimeoutException") || name.contains("UnknownHostException")) {
                    openUntilMs.set(System.currentTimeMillis() + COOLDOWN_MS);
                    return;
                }
            }
        }

        public static void tripNow() {
            openUntilMs.set(System.currentTimeMillis() + COOLDOWN_MS);
        }

        public static void recordSuccess() {
            if (openUntilMs.get() != 0L) openUntilMs.set(0L);
        }

        public static void reset() {
            openUntilMs.set(0L);
        }
    }
}
