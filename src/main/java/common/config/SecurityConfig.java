package common.config;

import common.security.JwtAuthFilter;
import common.security.SecurityResponseWriter;
import controller.alert.AlertLiveController;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Spring Security 配置：无状态 JWT + 放行登录注册等公开接口。
 */
@Configuration
@EnableWebSecurity//@EnableWebSecurity：正式开启 Spring Security 的 Web 安全功能
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final SecurityResponseWriter securityResponseWriter;

    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtServletRegistration(JwtAuthFilter filter) {
        // JWT 仅在明确加入它的安全链运行，服务凭据由相应的链校验。
        var registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }//加密用BCrypt吧

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();//new CorsConfiguration()：创建一个跨域配置对象。
        config.setAllowedOriginPatterns(List.of("*"));//：允许任何来源（前端地址）。
        config.setAllowedMethods(List.of("*"));//：允许任何 HTTP 方法（GET/POST/PUT/DELETE…）
        config.setAllowedHeaders(List.of("*"));//：允许任何请求头
        config.setAllowCredentials(true);//：允许带 Cookie/凭证
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();//一个「按 URL 路径提供跨域配置」的容器，本来的话一个CorsConfiguration（）就是全局配置的容器，当然也可以一个前端传回来的路径专门设置一个cors配置
        source.registerCorsConfiguration("/**", config);//：把上面这套配置应用到所有路径
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {//HttpSecurity http是配置构建器（Builder）
        http
            .csrf(AbstractHttpConfigurer::disable)//Cross-Site Request Forgery（跨站请求伪造），这里我没不开启这个防御，因为我们用JWT
            .cors(Customizer.withDefaults())/*启用 CORS，并且用「默认配置」。
                                            Customizer.withDefaults() 意思是「用默认方式配置」。Spring 会去找容器里的 CorsConfigurationSource Bean——就是上面那个方法返回的对象——用它来处理跨域。*/
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))//意思是服务器不创建也不使用 Session。因为我们用 JWT，每次请求都自己带 token，不需要服务器记住你是谁。这正好对应我们之前讲的「JWT 无状态」
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, exception) ->
                    securityResponseWriter.write(response, HttpServletResponse.SC_UNAUTHORIZED, "未登录或登录已失效"))
                .accessDeniedHandler((request, response, exception) ->
                    securityResponseWriter.write(response, HttpServletResponse.SC_FORBIDDEN, "无权限访问"))
            )
            .authorizeHttpRequests(auth -> auth
                // SSE 初次连接仍需认证，异步收尾转发不会创建新订阅。
                .requestMatchers(request -> request.getDispatcherType() == DispatcherType.ASYNC
                        && request.getRequestURI().equals(request.getContextPath() + AlertLiveController.PATH)).permitAll()
                .requestMatchers(
                        "/api/auth/login",
                        "/api/auth/register",
                        "/api/auth/refresh",
                        "/api/auth/fleets"
                ).permitAll()
                .requestMatchers("/api/auth/users/**").hasRole("PLATFORM_ADMIN")//「禁用/启用账号」这个接口只有平台管理员能调。
                .requestMatchers("/api/fleets/**", "/api/drivers/**").hasRole("PLATFORM_ADMIN")//车队和司机档案接口只有平台管理员能管。
                // 司机只可进入数字 ID 的详情路由，绑定关系在详情查询中校验。
                .requestMatchers(HttpMethod.GET, "/api/vehicles/{id:[0-9]+}").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers(HttpMethod.HEAD, "/api/vehicles/{id:[0-9]+}").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers("/api/vehicles", "/api/vehicles/**").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/operation-logs", "/api/operation-logs/**").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/report-jobs", "/api/report-jobs/**").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/operations/workforce", "/api/operations/workforce/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers("/api/operations/fleet-care", "/api/operations/fleet-care/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers("/api/operations/driver-safety-rating/me").hasRole("DRIVER")
                .requestMatchers("/api/operations", "/api/operations/**").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/cameras", "/api/cameras/**").hasRole("PLATFORM_ADMIN")//摄像头配置的读写接口都属于管理员功能。
                .requestMatchers("/upload/alerts", "/upload/alerts/**", "/upload/appeals", "/upload/appeals/**", "/upload/reports", "/upload/reports/**").denyAll()
                // 角色决定能执行哪类操作；具体记录是否属于该司机，还要由 Service 再检查。
                .requestMatchers("/api/scores/ranking").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/scores", "/api/scores/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers(HttpMethod.POST, "/api/appeals/*/decision").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/appeals", "/api/appeals/*/supplements", "/api/appeals/*/withdraw", "/api/appeals/*/materials").hasRole("DRIVER")
                .requestMatchers(HttpMethod.GET, "/api/appeals/*/evidence-video").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.HEAD, "/api/appeals/*/evidence-video").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/appeals", "/api/appeals/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers(HttpMethod.HEAD, "/api/appeals", "/api/appeals/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers("/api/appeals", "/api/appeals/**").denyAll()
                .requestMatchers(HttpMethod.POST, AlertLiveController.TICKET_PATH).hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                // EventSource 请求只在精确的订阅入口核销票据。
                .requestMatchers(request -> "GET".equals(request.getMethod())
                        && request.getRequestURI().equals(request.getContextPath() + AlertLiveController.PATH)
                        && request.getParameter("ticket") != null).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/alerts/*/reviews").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/alerts/export").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.HEAD, "/api/alerts/export").hasRole("PLATFORM_ADMIN")
                .requestMatchers("/api/alerts/rule-configuration").hasRole("PLATFORM_ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/alerts", "/api/alerts/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers(HttpMethod.HEAD, "/api/alerts", "/api/alerts/**").hasAnyRole("PLATFORM_ADMIN", "DRIVER")
                .requestMatchers("/api/alerts", "/api/alerts/**").denyAll()
                .requestMatchers(HttpMethod.POST, "/api/vehicle-telemetry").hasRole("DRIVER")
                .requestMatchers("/api/vehicle-telemetry", "/api/vehicle-telemetry/**").denyAll()
                .anyRequest().authenticated()//：其他请求都需要认证
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);//把我们的 jwtAuthFilter 插到 UsernamePasswordAuthenticationFilter 前面。后面的这个过滤器没有真的启动，只是为了方便各过滤器排队
        return http.build();//把刚才配置的所有规则，真正组装成一个 SecurityFilterChain 对象并返回。自动注册之后就不管了，这个配置会自动生效的
    }
}
