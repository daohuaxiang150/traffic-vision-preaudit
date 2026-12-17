package com.zhengshen.security;

import com.zhengshen.common.enums.UserRole;
import com.zhengshen.config.ZhengshenProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

@Component
public class MediaTicketProvider {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final byte[] secretBytes;
    private final long ttlSeconds;

    public MediaTicketProvider(ZhengshenProperties properties) {
        String configured = properties.getMediaTicket().getSecret();
        if (configured == null || configured.isBlank()) {
            configured = properties.getJwt().getSecret();
        }
        if (configured == null || configured.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("Media ticket secret must be at least 32 bytes");
        }
        this.secretBytes = configured.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = properties.getMediaTicket().getTtlSeconds();
    }

    public record TicketPayload(long mediaId, long userId, UserRole role, long expiresAtEpochSeconds) {
    }

    public String issueTicket(long mediaId, long userId, UserRole role) {
        return issueTicket(mediaId, userId, role, Instant.now().plusSeconds(ttlSeconds).getEpochSecond());
    }

    public String issueTicket(long mediaId, long userId, UserRole role, long expiresAtEpochSeconds) {
        String rawPayload = mediaId + "|" + userId + "|" + role.name() + "|" + expiresAtEpochSeconds;
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(rawPayload.getBytes(StandardCharsets.UTF_8));
        String signature = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(sign(encodedPayload.getBytes(StandardCharsets.UTF_8)));
        return encodedPayload + "." + signature;
    }

    public Optional<TicketPayload> verifyTicket(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        int dotIndex = ticket.indexOf('.');
        if (dotIndex <= 0 || dotIndex >= ticket.length() - 1 || ticket.indexOf('.', dotIndex + 1) != -1) {
            return Optional.empty();
        }
        String encodedPayload = ticket.substring(0, dotIndex);
        String encodedSignature = ticket.substring(dotIndex + 1);
        try {
            byte[] providedSig = Base64.getUrlDecoder().decode(encodedSignature);
            byte[] expectedSig = sign(encodedPayload.getBytes(StandardCharsets.UTF_8));
            if (!MessageDigest.isEqual(providedSig, expectedSig)) {
                return Optional.empty();
            }
            String decoded = new String(Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|");
            if (parts.length != 4) {
                return Optional.empty();
            }
            long mediaId = Long.parseLong(parts[0]);
            long userId = Long.parseLong(parts[1]);
            UserRole role = UserRole.valueOf(parts[2]);
            long exp = Long.parseLong(parts[3]);
            if (Instant.now().getEpochSecond() > exp) {
                return Optional.empty();
            }
            return Optional.of(new TicketPayload(mediaId, userId, role, exp));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private byte[] sign(byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", ex);
        }
    }
}
