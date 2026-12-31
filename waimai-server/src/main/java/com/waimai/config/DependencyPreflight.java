package com.waimai.config;

import com.waimai.common.cache.HotCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;

/**
 * 依赖服务「启动前置」：在 Spring 容器 refresh 之前（ApplicationPreparedEvent）
 * 拉起 docker 依赖（默认 Redis / RabbitMQ / AI），并在本地无 Docker 时自动优雅降级：
 * - Redis 不可达时提前开启短熔断，全链路平滑回退 MySQL / 本地内存兜底；
 * - RabbitMQ 不可达时自动暂停 AMQP 监听器（超时关单由 ScheduleJobs 每分钟定时兜底），彻底消除每 5 秒报错刷屏。
 */
@Slf4j
public class DependencyPreflight implements ApplicationListener<ApplicationPreparedEvent> {

    private static final String SHUTDOWN_HOOK_NAME = "waimai-deps-shutdown";

    @Override
    public void onApplicationEvent(ApplicationPreparedEvent event) {
        ConfigurableEnvironment env = event.getApplicationContext().getEnvironment();
        DependencyLifecycleManager.Config config = DependencyLifecycleManager.Config.from(env);

        DependencyLifecycleManager manager = new DependencyLifecycleManager(config);
        boolean managed = manager.start();
        if (managed && config.stopOnShutdown()) {
            Runtime.getRuntime().addShutdownHook(new Thread(manager::stop, SHUTDOWN_HOOK_NAME));
            log.info("[依赖] 已注册关闭钩子（{}）：后端退出时会一并停止 {}",
                    SHUTDOWN_HOOK_NAME, config.services());
        }

        // 仅在本地开发托管模式（waimai.deps.auto-start=true）下进行离线静默降级：
        // 生产环境（auto-start=false）绝不因容器启动时序差 1s 就误熔断 Redis 或永久关闭 RabbitMQ 监听器。
        if (!config.autoStart()) {
            return;
        }

        // 启动前快速探测 Redis / RabbitMQ 实际连通性（200ms 超时），离线时自动切静默降级模式
        String redisHost = env.getProperty("spring.data.redis.host", "localhost");
        int redisPort = env.getProperty("spring.data.redis.port", Integer.class, 6379);
        if (!isPortOpen(redisHost, redisPort)) {
            HotCache.RedisCircuit.tripNow();
            log.info("[依赖] Redis ({}:{}) 未启动，已启用 L1 内存/DB 降级模式（Redis 上线后自动恢复）",
                    redisHost, redisPort);
        }

        String mqHost = env.getProperty("spring.rabbitmq.host", "localhost");
        int mqPort = env.getProperty("spring.rabbitmq.port", Integer.class, 5672);
        if (!isPortOpen(mqHost, mqPort)) {
            HotCache.MqCircuit.tripNow();
            env.getPropertySources().addFirst(new MapPropertySource("waimai-mq-offline-fallback",
                    Map.of("spring.rabbitmq.listener.simple.auto-startup", "false")));
            log.info("[依赖] RabbitMQ ({}:{}) 未启动，已暂停 AMQP 监听并开启发送侧短熔断（订单超时取消由定时任务兜底）",
                    mqHost, mqPort);
        }
    }

    private static boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 200);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
