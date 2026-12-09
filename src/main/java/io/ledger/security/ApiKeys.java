package io.ledger.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Generates and hashes API keys (ADR 0020). */
public final class ApiKeys {

    /** Prefix makes leaked keys easy to spot (e.g. by secret scanners in git or logs). */
    public static final String PREFIX = "lk_";

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    /** "lk_" + 32 random bytes (256 bits), Base64url. Shown to the client once, never stored. */
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * SHA-256 hex. A fast hash is right here: the key has 256 random bits, so guessing is hopeless
     * however fast the hash is. bcrypt/argon2 exist to slow down guessing of low-entropy human
     * passwords, and would add tens of milliseconds to every request for no gain.
     */
    public static String hash(String apiKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(apiKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every JVM", e);
        }
    }
}
