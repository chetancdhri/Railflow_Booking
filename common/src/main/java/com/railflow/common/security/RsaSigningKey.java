package com.railflow.common.security;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The RSA key auth-service signs access tokens with. Only auth-service holds the private half; every other
 * service verifies with the public half it downloads from {@code /.well-known/jwks.json}.
 *
 * <p>The key id ({@code kid}) is the RFC 7638 JWK thumbprint, so it is stable for a given key and changes
 * automatically on rotation: verifiers that see an unknown {@code kid} simply re-fetch the JWKS.
 */
public final class RsaSigningKey {

    private static final Logger log = LoggerFactory.getLogger(RsaSigningKey.class);
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();

    private final RSAPrivateCrtKey privateKey;
    private final RSAPublicKey publicKey;
    private final String kid;

    private RsaSigningKey(RSAPrivateCrtKey privateKey, RSAPublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
        this.kid = thumbprint(publicKey);
    }

    /** Loads a PKCS#8 PEM ("-----BEGIN PRIVATE KEY-----"), or generates a throw-away key when none is given. */
    public static RsaSigningKey fromPemOrEphemeral(String pem) {
        try {
            if (pem == null || pem.isBlank()) {
                log.warn("No JWT private key configured (railflow.security.private-key / JWT_PRIVATE_KEY): generating an "
                        + "ephemeral RSA key. Tokens will not survive a restart and replicas will not share keys. "
                        + "Never run like this in production.");
                KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
                gen.initialize(2048);
                KeyPair kp = gen.generateKeyPair();
                return new RsaSigningKey((RSAPrivateCrtKey) kp.getPrivate(), (RSAPublicKey) kp.getPublic());
            }
            String body = pem.replace("\\n", "\n")
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
            KeyFactory kf = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey priv = (RSAPrivateCrtKey) kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
            RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
            if (pub.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("JWT RSA key must be at least 2048 bits");
            }
            return new RsaSigningKey(priv, pub);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid JWT private key (expected PKCS#8 PEM)", e);
        }
    }

    public RSAPrivateCrtKey privateKey() {
        return privateKey;
    }

    public RSAPublicKey publicKey() {
        return publicKey;
    }

    public String kid() {
        return kid;
    }

    /** The public JWK Set document served at {@code /.well-known/jwks.json}. */
    public Map<String, Object> jwks() {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("kid", kid);
        jwk.put("n", b64(publicKey.getModulus()));
        jwk.put("e", b64(publicKey.getPublicExponent()));
        return Map.of("keys", List.of(jwk));
    }

    static String b64(BigInteger v) {
        byte[] bytes = v.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {        // drop the sign byte
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            bytes = trimmed;
        }
        return B64URL.encodeToString(bytes);
    }

    /** RFC 7638: SHA-256 over the canonical JSON of the required members, in lexicographic order. */
    static String thumbprint(RSAPublicKey key) {
        try {
            String canonical = "{\"e\":\"" + b64(key.getPublicExponent()) + "\",\"kty\":\"RSA\",\"n\":\""
                    + b64(key.getModulus()) + "\"}";
            return B64URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
