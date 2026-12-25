package com.tomatolive.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;

import com.tomatolive.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;
    private static final String ROLE_CLAIM = "role";

    private final SecretKey secretKey;
    private final long expirationSeconds;

    public JwtService(AppProperties appProperties) {
        String secret = appProperties.jwt() != null ? appProperties.jwt().secret() : null;
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET must be configured");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256");
        }
        this.secretKey = Keys.hmacShaKeyFor(keyBytes);
        long exp = appProperties.jwt().expirationSeconds();
        this.expirationSeconds = exp > 0 ? exp : 86400L;
    }

    public String generateToken(String actorId, Role role) {
        Instant now = Instant.now();
        Instant expiry = now.plusSeconds(expirationSeconds);
        return Jwts.builder()
                .subject(actorId)
                .claim(ROLE_CLAIM, role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(secretKey, Jwts.SIG.HS256)
                .compact();
    }

    public ActorPrincipal parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String subject = claims.getSubject();
            String roleStr = claims.get(ROLE_CLAIM, String.class);
            if (subject == null || subject.isBlank() || roleStr == null || roleStr.isBlank()) {
                throw new JwtException("JWT is missing required claims");
            }
            Role role = Role.valueOf(roleStr);
            return new ActorPrincipal(subject, role);
        } catch (IllegalArgumentException ex) {
            throw new JwtException("Invalid role claim in JWT", ex);
        }
    }
}
