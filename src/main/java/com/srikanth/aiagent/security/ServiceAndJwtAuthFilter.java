package com.srikanth.aiagent.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

/**
 * Cryptographic authentication filter:
 * 1) Validates Bearer JWT signed by auth-service (extracts ROLE_* & asset:* claims), OR
 * 2) Validates constant-time X-Internal-Service-Key for trusted backend-to-agent calls.
 * Never trusts an unauthenticated caller-supplied X-Admin-Role header.
 */
@Component
public class ServiceAndJwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final String internalServiceKey;

    public ServiceAndJwtAuthFilter(
            JwtService jwtService,
            @Value("${app.services.internal-key:}") String internalServiceKey) {
        this.jwtService = jwtService;
        this.internalServiceKey = internalServiceKey;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");
        String serviceKeyHeader = request.getHeader("X-Internal-Service-Key");

        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();
            try {
                Claims claims = jwtService.parseAndValidate(token);
                Set<String> authStrings = jwtService.extractAuthorities(claims);
                var granted = authStrings.stream().map(SimpleGrantedAuthority::new).toList();
                var authentication = new UsernamePasswordAuthenticationToken(claims.getSubject(), null, granted);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (Exception ignored) {
                SecurityContextHolder.clearContext();
            }
        } else if (serviceKeyHeader != null && !serviceKeyHeader.isBlank()
                && internalServiceKey != null && !internalServiceKey.isBlank()) {
            boolean matches = MessageDigest.isEqual(
                    serviceKeyHeader.getBytes(StandardCharsets.UTF_8),
                    internalServiceKey.getBytes(StandardCharsets.UTF_8)
            );
            if (matches) {
                String adminEmail = request.getHeader("X-Admin-Email");
                String principal = (adminEmail != null && !adminEmail.isBlank()) ? adminEmail.trim() : "internal-service";
                var granted = List.of(
                        new SimpleGrantedAuthority("ROLE_ADMIN"),
                        new SimpleGrantedAuthority("asset:tickets:admin")
                );
                var authentication = new UsernamePasswordAuthenticationToken(principal, null, granted);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        }

        filterChain.doFilter(request, response);
    }
}
