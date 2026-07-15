package com.osagent.backend.security;

import org.springframework.security.core.*;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.*;

public record UserPrincipal(Long id, String username, Collection<? extends GrantedAuthority> authorities)
        implements org.springframework.security.core.userdetails.UserDetails {
    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return "";
    }

    public boolean isAccountNonExpired() {
        return true;
    }

    public boolean isAccountNonLocked() {
        return true;
    }

    public boolean isCredentialsNonExpired() {
        return true;
    }

    public boolean isEnabled() {
        return true;
    }

    public static UserPrincipal of(Map<String, Object> claims) {
        Long id = Long.valueOf(String.valueOf(claims.get("sub")));
        String u = String.valueOf(claims.get("username"));
        List<GrantedAuthority> auth = new ArrayList<>();
        Object roles = claims.get("roles");
        if (roles instanceof List<?> r)
            r.forEach(x -> auth.add(new SimpleGrantedAuthority("ROLE_" + x)));
        Object perms = claims.get("perms");
        if (perms instanceof List<?> p)
            p.forEach(x -> auth.add(new SimpleGrantedAuthority(String.valueOf(x))));
        return new UserPrincipal(id, u, auth);
    }
}
