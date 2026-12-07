package com.railflow.common.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "railflow.security")
public class JwtProperties {

    /** Where verifiers download auth-service's public keys. */
    private java.net.URI jwksUri = java.net.URI.create("http://localhost:8081/.well-known/jwks.json");
    /** Rate limit for re-fetching the JWKS when a token carries an unknown key id. */
    private Duration jwksMinRefreshInterval = Duration.ofSeconds(30);
    /** Fetch the JWKS in the background at startup and every 10 minutes. */
    private boolean jwksPrefetch = true;
    /** Issuer only: PKCS#8 PEM private key. Empty = ephemeral key (dev only). */
    private String privateKey;
    private String issuer = "railflow";
    private Duration accessTokenTtl = Duration.ofMinutes(15);
    private Duration refreshTokenTtl = Duration.ofDays(7);
    /** Ant-style paths that do not require authentication (servlet services). */
    private List<String> publicPaths = new ArrayList<>();

    public java.net.URI getJwksUri() { return jwksUri; }
    public void setJwksUri(java.net.URI jwksUri) { this.jwksUri = jwksUri; }
    public Duration getJwksMinRefreshInterval() { return jwksMinRefreshInterval; }
    public void setJwksMinRefreshInterval(Duration d) { this.jwksMinRefreshInterval = d; }
    public boolean isJwksPrefetch() { return jwksPrefetch; }
    public void setJwksPrefetch(boolean jwksPrefetch) { this.jwksPrefetch = jwksPrefetch; }
    public String getPrivateKey() { return privateKey; }
    public void setPrivateKey(String privateKey) { this.privateKey = privateKey; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public Duration getAccessTokenTtl() { return accessTokenTtl; }
    public void setAccessTokenTtl(Duration accessTokenTtl) { this.accessTokenTtl = accessTokenTtl; }
    public Duration getRefreshTokenTtl() { return refreshTokenTtl; }
    public void setRefreshTokenTtl(Duration refreshTokenTtl) { this.refreshTokenTtl = refreshTokenTtl; }
    public List<String> getPublicPaths() { return publicPaths; }
    public void setPublicPaths(List<String> publicPaths) { this.publicPaths = publicPaths; }
}
