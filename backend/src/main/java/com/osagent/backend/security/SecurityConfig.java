package com.osagent.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.common.ApiResponse;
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
import java.util.List;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    private final JwtFilter jwtFilter;
    public SecurityConfig(JwtFilter jwtFilter){ this.jwtFilter=jwtFilter; }
    @Bean PasswordEncoder passwordEncoder(){ return new BCryptPasswordEncoder(); }
    @Bean SecurityFilterChain filter(HttpSecurity http) throws Exception {
        ObjectMapper om = new ObjectMapper();
        http.csrf(csrf->csrf.disable()).cors(c->c.configurationSource(cors())).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.requestMatchers(
                "/auth/login","/actuator/health",
                "/v3/api-docs/**","/swagger-ui/**","/swagger-ui.html",
                "/api/v1/agentservice/**","/api/v1/metrics/**","/api/v1/runs/**",
                "/api/v1/approvals/**","/api/v1/audit/**",
                "/agent/runs/**"  // SSE 端点：异步分发时 AuthorizationFilter 会重新鉴权，需放行
            ).permitAll().anyRequest().authenticated())
            .exceptionHandling(e->e
                .authenticationEntryPoint((req,res,ex)->{if(res.isCommitted()) return; res.setContentType(MediaType.APPLICATION_JSON_VALUE);res.setStatus(401);res.getWriter().write(om.writeValueAsString(ApiResponse.fail("AUTH_401","未登录或token已过期")));})
                .accessDeniedHandler((req,res,ex)->{if(res.isCommitted()) return; res.setContentType(MediaType.APPLICATION_JSON_VALUE);res.setStatus(403);res.getWriter().write(om.writeValueAsString(ApiResponse.fail("AUTH_403","无权访问")));}))
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    @Bean CorsConfigurationSource cors(){ CorsConfiguration cfg=new CorsConfiguration(); cfg.setAllowedOriginPatterns(List.of("*")); cfg.setAllowedMethods(List.of("GET","POST","PUT","DELETE","OPTIONS")); cfg.setAllowedHeaders(List.of("*")); cfg.setAllowCredentials(true); UrlBasedCorsConfigurationSource s=new UrlBasedCorsConfigurationSource(); s.registerCorsConfiguration("/**",cfg); return s; }
}
