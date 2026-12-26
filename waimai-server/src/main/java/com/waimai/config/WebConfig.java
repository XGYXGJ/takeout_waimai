package com.waimai.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import com.waimai.interceptor.AuthInterceptor;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.interceptor.PlatformLogInterceptor platformLogInterceptor;

    @Value("${waimai.upload.dir:./uploads}")
    private String uploadDir;

    public WebConfig(AuthInterceptor authInterceptor) {
        this.authInterceptor = authInterceptor;
    }

    @Bean
    public RestTemplate restTemplate() {
        // new RestTemplate() 默认没有任何超时，AI 服务一旦卡住会把后端线程永久挂住。
        // zen 免费模型单次可能十几秒、本地 Ollama 更久，所以读超时给足但要封顶。
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(120_000);
        return new RestTemplate(factory);
    }

    /**
     * 通用业务异步线程池（替代 Spring Boot 因自定义 Executor Bean 退避掉的默认 applicationTaskExecutor）。
     * 标记 @Primary 确保 BehaviorStatsService / RecommendService / RiderService 在未开启 -parameters 编译时也能唯一注入。
     */
    @Primary
    @Bean(name = {"applicationTaskExecutor", "taskExecutor"})
    public ThreadPoolTaskExecutor applicationTaskExecutor() {
        ThreadPoolTaskExecutor exec = new ThreadPoolTaskExecutor();
        exec.setCorePoolSize(8);
        exec.setMaxPoolSize(32);
        exec.setQueueCapacity(200);
        exec.setThreadNamePrefix("task-");
        exec.setWaitForTasksToCompleteOnShutdown(false);
        return exec;
    }

    /** AI SSE 流式输出独立异步线程池，避免流式生成长时间占用 Tomcat 工作线程 */
    @Bean("aiStreamExecutor")
    public ThreadPoolTaskExecutor aiStreamExecutor() {
        ThreadPoolTaskExecutor exec = new ThreadPoolTaskExecutor();
        exec.setCorePoolSize(8);
        exec.setMaxPoolSize(32);
        exec.setQueueCapacity(100);
        exec.setThreadNamePrefix("ai-sse-");
        exec.setWaitForTasksToCompleteOnShutdown(false);
        return exec;
    }

    /** 最外层请求清理 Filter：兜底保证任何同步/异步/拦截器排除路径在归还 Tomcat 线程前均清空 UserContext */
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<org.springframework.web.filter.OncePerRequestFilter> userContextCleanupFilter() {
        var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<org.springframework.web.filter.OncePerRequestFilter>();
        reg.setFilter(new org.springframework.web.filter.OncePerRequestFilter() {
            @Override
            protected boolean shouldNotFilterAsyncDispatch() {
                return false;
            }

            @Override
            protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest req,
                                            jakarta.servlet.http.HttpServletResponse res,
                                            jakarta.servlet.FilterChain chain)
                    throws jakarta.servlet.ServletException, java.io.IOException {
                try {
                    chain.doFilter(req, res);
                } finally {
                    com.waimai.common.context.UserContext.clear();
                }
            }
        });
        reg.addUrlPatterns("/*");
        reg.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
        return reg;
    }

    /** 全平台行为日志独立有界线程池（满队列静默丢弃），避免高峰期日志写库挤压业务异步任务 */
    @Bean("platformLogExecutor")
    public ThreadPoolTaskExecutor platformLogExecutor() {
        ThreadPoolTaskExecutor exec = new ThreadPoolTaskExecutor();
        exec.setCorePoolSize(2);
        exec.setMaxPoolSize(4);
        exec.setQueueCapacity(500);
        exec.setThreadNamePrefix("plog-");
        exec.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
        exec.setWaitForTasksToCompleteOnShutdown(false);
        return exec;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // PlatformLogInterceptor 注册在 AuthInterceptor 之前，确保 401/403 鉴权拦截失败也能触发 afterCompletion 留痕；
        // 成功请求由 PlatformLogInterceptor 通过 UserContext / 请求属性 / JWT 解析操作人身份。
        if (platformLogInterceptor != null) {
            registry.addInterceptor(platformLogInterceptor)
                    .addPathPatterns("/api/**");
        }
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        // 认证（无需登录；logout 放行以便 access token 过期后仍可吊销 refresh token）
                        "/api/auth/login", "/api/auth/register", "/api/auth/refresh", "/api/auth/logout", "/api/auth/captcha",
                        // 通用
                        "/api/common/config/map", "/api/common/health", "/api/common/storage/public-config",
                        // AI 工具系统（AI 服务内部调用，不带用户 JWT，权限由 ToolExecutor 校验）
                        "/api/ai-tools/**");
    }

    @org.springframework.beans.factory.annotation.Value("${waimai.cors.allowed-origin-patterns:*}")
    private String corsAllowedOriginPatterns = "*";

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] patterns = java.util.Arrays.stream((corsAllowedOriginPatterns == null ? "" : corsAllowedOriginPatterns).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        // 显式配置了允许来源时才放行对应 Origin Pattern；生产环境留空则默认仅允许同源，不回退为 *
        if (patterns.length > 0) {
            registry.addMapping("/**")
                    .allowedOriginPatterns(patterns)
                    .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                    .allowedHeaders("*")
                    .allowCredentials(true);
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // /uploads/** 现由 AssetController 统一接管（优先 302 跳转线上 OSS，失败或 ?fallback=local 时自动回退本地 uploads/）
    }
}
