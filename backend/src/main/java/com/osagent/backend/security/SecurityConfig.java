package com.osagent.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.common.ApiResponse;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.*;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.*;
import java.io.IOException;
import java.util.List;
import java.util.Map;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    private final JwtFilter jwtFilter;
    public SecurityConfig(JwtFilter jwtFilter){ this.jwtFilter=jwtFilter; }
    @Bean PasswordEncoder passwordEncoder(){ return new BCryptPasswordEncoder(); }
    @Bean SecurityFilterChain filter(HttpSecurity http) throws Exception {
        ObjectMapper om = new ObjectMapper();
        http.csrf(csrf->csrf.disable()).cors(c->c.configurationSource(cors())).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a
                // SSE 首次连接与任务操作均需认证，仅放行容器内部的异步和错误分发。
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers("/auth/login", "/actuator/health", "/actuator/health/readiness",
                    "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(e->e
                .authenticationEntryPoint((req,res,ex)->authError(om,req,res,401,"未登录或登录已过期"))
                .accessDeniedHandler((req,res,ex)->authError(om,req,res,403,"无权访问")))
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    private void authError(ObjectMapper om, HttpServletRequest req, HttpServletResponse res, int status, String detail)
            throws IOException {
        if (res.isCommitted()) return;
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        boolean runtime = req.getRequestURI().startsWith(req.getContextPath() + "/runtime/");
        om.writeValue(res.getOutputStream(), runtime ? Map.of("detail", detail)
            : ApiResponse.fail("AUTH_" + status, detail));
    }
    @Bean CorsConfigurationSource cors(){ CorsConfiguration cfg=new CorsConfiguration(); cfg.setAllowedOriginPatterns(List.of("*")); cfg.setAllowedMethods(List.of("GET","POST","PUT","DELETE","OPTIONS")); cfg.setAllowedHeaders(List.of("*")); cfg.setAllowCredentials(true); UrlBasedCorsConfigurationSource s=new UrlBasedCorsConfigurationSource(); s.registerCorsConfiguration("/**",cfg); return s; }
}
