package com.tomatolive.payment;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.tomatolive.common.UnauthorizedException;
import com.tomatolive.config.AppProperties;
import org.springframework.stereotype.Component;

@Component
public class PaymentSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secretBytes;
    private final long maxAgeSeconds;

    public PaymentSignatureVerifier(AppProperties appProperties) {
        String secret = appProperties.webhook() != null ? appProperties.webhook().secret() : null;
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("WEBHOOK_SECRET must be configured");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        long maxAge = appProperties.webhook().maxAgeSeconds();
        this.maxAgeSeconds = maxAge > 0 ? maxAge : 300L;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new UnauthorizedException("INVALID_SIGNATURE", "Missing X-Signature header");
        }

        String timestampPart = null;
        String providedSignature = null;

        for (String segment : signatureHeader.split(",")) {
            String trimmed = segment.trim();
            int eqIndex = trimmed.indexOf('=');
            if (eqIndex <= 0 || eqIndex == trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eqIndex).trim();
            String value = trimmed.substring(eqIndex + 1).trim();
            if ("t".equals(key)) {
                timestampPart = value;
            } else if ("v1".equals(key)) {
                providedSignature = value;
            }
        }

        if (timestampPart == null || providedSignature == null) {
            throw new UnauthorizedException(
                    "INVALID_SIGNATURE",
                    "X-Signature header must contain t=<unix_seconds>,v1=<hex_hmac_sha256>"
            );
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampPart);
        } catch (NumberFormatException ex) {
            throw new UnauthorizedException("INVALID_SIGNATURE", "Invalid timestamp in X-Signature header");
        }

        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - timestamp) > maxAgeSeconds) {
            throw new UnauthorizedException("SIGNATURE_EXPIRED", "Webhook timestamp is outside the 5-minute window");
        }

        byte[] expectedHex = computeHmacHex(timestampPart, rawBody).getBytes(StandardCharsets.UTF_8);
        byte[] providedHex = providedSignature.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);

        if (!MessageDigest.isEqual(expectedHex, providedHex)) {
            throw new UnauthorizedException("INVALID_SIGNATURE", "Invalid webhook signature");
        }
    }

    String computeHmacHex(String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            mac.update(timestamp.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            if (rawBody != null && rawBody.length > 0) {
                mac.update(rawBody);
            }
            return HEX.formatHex(mac.doFinal());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
