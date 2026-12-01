package io.github.opendonationassistant.tribute.webhook;

import io.github.opendonationassistant.rabbit.TokenRPC;
import io.github.opendonationassistant.rabbit.TokenRPC.TokenRequest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * Verifies Tribute's {@code trbt-signature} header.
 *
 * <p>Tribute signs every webhook with HMAC-SHA256 over the raw request body, keyed with the
 * streamer's Tribute API key. That key is exactly the value recipient-service stores as the
 * {@code Tribute} token, whose id arrives in {@code TokenSettingsChanged}, so the key is resolved
 * over the existing token RPC instead of being copied into this service's database.
 *
 * <p>The API key can be the only source of truth for authenticity here: {@code recipientId} is the
 * public ODA username, so without the signature anyone could forge a donation into the overlay.
 */
@Singleton
public class TributeWebhookSigner {

  private static final String ALGORITHM = "HmacSHA256";
  private static final long DEFAULT_KEY_CACHE_MILLIS = 30_000;
  private static final int MAX_CACHED_KEYS = 1_000;

  private final TokenRPC tokenRPC;
  private final long keyCacheMillis;
  private final Map<String, CachedKey> keyCache = new ConcurrentHashMap<>();

  @Inject
  public TributeWebhookSigner(TokenRPC tokenRPC) {
    this(tokenRPC, DEFAULT_KEY_CACHE_MILLIS);
  }

  TributeWebhookSigner(TokenRPC tokenRPC, long keyCacheMillis) {
    this.tokenRPC = tokenRPC;
    this.keyCacheMillis = keyCacheMillis;
  }

  private record CachedKey(String value, long expiresAt) {}

  /** Outcome of a verification attempt; only {@link #VERIFIED} lets the request through. */
  public enum Result {
    VERIFIED,
    MISSING_SIGNATURE,
    MISSING_TOKEN_ID,
    TOKEN_UNAVAILABLE,
    MISMATCH,
  }

  public Result verify(
    String recipientId,
    @Nullable String tokenId,
    byte[] body,
    @Nullable String signature
  ) {
    if (signature == null || signature.isBlank()) {
      return Result.MISSING_SIGNATURE;
    }
    if (tokenId == null || tokenId.isBlank()) {
      return Result.MISSING_TOKEN_ID;
    }
    var apiKey = apiKey(recipientId, tokenId);
    if (apiKey == null) {
      return Result.TOKEN_UNAVAILABLE;
    }
    return matches(hmac(apiKey, body), signature)
      ? Result.VERIFIED
      : Result.MISMATCH;
  }

  /**
   * Resolves the streamer's Tribute API key over the token RPC, cached for a short while: the
   * endpoint is unauthenticated, so without a cache every request that merely carries a signature
   * header would cost a broker round-trip and a token read in recipient-service. Only successful
   * lookups are cached, and the TTL is far below Tribute's retry window, so a rotated key costs at
   * most one TTL of rejections (which Tribute retries anyway).
   */
  private @Nullable String apiKey(String recipientId, String tokenId) {
    var cached = keyCache.get(tokenId);
    if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
      return cached.value();
    }
    if (keyCache.size() >= MAX_CACHED_KEYS) {
      keyCache.clear();
    }
    // `compute` serialises concurrent callers of the same token id, so a burst that arrives at the
    // TTL boundary resolves the key once instead of once per delivery.
    var fresh = keyCache.compute(tokenId, (id, existing) -> {
      if (
        existing != null && existing.expiresAt() > System.currentTimeMillis()
      ) {
        return existing;
      }
      var resolved = resolveApiKey(recipientId, id);
      if (resolved == null) {
        // Do not cache a failure: the next delivery tries again.
        return null;
      }
      return new CachedKey(
        resolved,
        System.currentTimeMillis() + keyCacheMillis
      );
    });
    return fresh == null ? null : fresh.value();
  }

  private @Nullable String resolveApiKey(String recipientId, String tokenId) {
    // TODO update/refactor when TokenRPC will use CompletableFuture as return type
    try {
      var response = tokenRPC.token(new TokenRequest(recipientId, tokenId));
      if (
        response == null ||
        response.token() == null ||
        response.token().isBlank()
      ) {
        return null;
      }
      return response.token();
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static byte[] hmac(String apiKey, byte[] body) {
    try {
      var mac = Mac.getInstance(ALGORITHM);
      mac.init(
        new SecretKeySpec(apiKey.getBytes(StandardCharsets.UTF_8), ALGORITHM)
      );
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 is not available", e);
    }
  }

  /**
   * Tribute documents the header as "HMAC-SHA256 signature" without pinning an encoding, so the hex
   * and base64 renderings of the same digest are accepted. Every candidate is derived from the same
   * secret, so this widens no attacker's options.
   */
  private static boolean matches(byte[] expected, String signature) {
    var provided = signature.trim();
    var hex = toHex(expected);
    if (constantEquals(hex, provided.toLowerCase(Locale.ROOT))) {
      return true;
    }
    if (
      constantEquals(Base64.getEncoder().encodeToString(expected), provided)
    ) {
      return true;
    }
    return constantEquals(
      Base64.getUrlEncoder().withoutPadding().encodeToString(expected),
      provided
    );
  }

  private static boolean constantEquals(String expected, String provided) {
    return MessageDigest.isEqual(
      expected.getBytes(StandardCharsets.UTF_8),
      provided.getBytes(StandardCharsets.UTF_8)
    );
  }

  private static String toHex(byte[] bytes) {
    var hex = new StringBuilder(bytes.length * 2);
    for (var b : bytes) {
      hex.append(Character.forDigit((b >> 4) & 0xF, 16));
      hex.append(Character.forDigit(b & 0xF, 16));
    }
    return hex.toString();
  }
}
