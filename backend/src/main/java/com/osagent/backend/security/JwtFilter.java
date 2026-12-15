package com.osagent.backend.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@Component
public class JwtFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(JwtFilter.class);
    private final JwtService jwt;
    @Value("${app.mcp.access-token:}") private String mcpToken;
    public JwtFilter(JwtService jwt){ this.jwt=jwt; }
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String auth=req.getHeader("Authorization"); String token=null;
        if(auth!=null && auth.startsWith("Bearer ")) token=auth.substring(7);
        boolean mcp = (req.getContextPath() + "/mcp").equals(req.getRequestURI());
        if (!mcp && token == null) token = req.getParameter("token");
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                UserPrincipal principal;
                if (mcp && mcpToken != null && !mcpToken.isBlank()
                        && MessageDigest.isEqual(mcpToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
                    // A dedicated MCP credential never becomes a signed-in console account.
                    principal = new UserPrincipal(-1L, "mcp-service",
                        List.of(new SimpleGrantedAuthority("tool:exec:read")));
                } else {
                    principal = UserPrincipal.of(jwt.verify(token));
                }
                SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(principal, null, principal.authorities()));
            } catch (Exception e) {
                log.debug("JWT 验证失败 [{} {}]", req.getMethod(), req.getRequestURI());
            }
        }
        chain.doFilter(req,res);
    }
}
