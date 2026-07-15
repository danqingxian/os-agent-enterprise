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

@Component
public class JwtFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(JwtFilter.class);
    private final JwtService jwt;
    public JwtFilter(JwtService jwt){ this.jwt=jwt; }
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String auth=req.getHeader("Authorization"); String token=null;
        if(auth!=null && auth.startsWith("Bearer ")) token=auth.substring(7);
        if(token==null && req.getParameter("token")!=null) token=req.getParameter("token");
        if(token!=null && SecurityContextHolder.getContext().getAuthentication()==null){
            try{ UserPrincipal p=UserPrincipal.of(jwt.verify(token)); SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(p, token, p.authorities())); }catch(Exception e){
                log.debug("JWT验证失败: {} [{} {}]", e.getMessage(), req.getMethod(), req.getRequestURI());
            }
        }
        chain.doFilter(req,res);
    }
}
