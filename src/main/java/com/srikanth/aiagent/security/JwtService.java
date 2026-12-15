package com.srikanth.aiagent.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final String expectedIssuer;
    private final String expectedAudience;

    public JwtService(
            @Value("${app.jwt.secret}") String base64Secret,
            @Value("${app.jwt.issuer:go-seek-auth}") String expectedIssuer,
            @Value("${app.jwt.audience:go-seek-ecosystem}") String expectedAudience) {
        this.signingKey = Keys.hmacShaKeyFor(Decoders.BASE64.decode(base64Secret));
        this.expectedIssuer = expectedIssuer;
        this.expectedAudience = expectedAudience;
    }

    public Claims parseAndValidate(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(expectedIssuer)
                .requireAudience(expectedAudience)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public Set<String> extractAuthorities(Claims claims) {
        Set<String> authorities = new HashSet<>();
        Object rolesObj = claims.get("roles");
        if (rolesObj instanceof Collection<?> list) {
            for (Object item : list) {
                if (item != null) {
                    String r = item.toString().trim().toUpperCase();
                    authorities.add(r.startsWith("ROLE_") ? r : "ROLE_" + r);
                }
            }
        }
        Object roleSingle = claims.get("role");
        if (roleSingle != null) {
            String r = roleSingle.toString().trim().toUpperCase();
            authorities.add(r.startsWith("ROLE_") ? r : "ROLE_" + r);
        }
        Object assetAccess = claims.get("assetAccess");
        if (assetAccess instanceof Collection<?> list) {
            for (Object item : list) {
                if (item != null) {
                    authorities.add(item.toString().trim());
                }
            }
        }
        return authorities;
    }
}
