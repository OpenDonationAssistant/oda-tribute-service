package io.github.opendonationassistant.tribute.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.opendonationassistant.rabbit.TokenRPC;
import io.github.opendonationassistant.rabbit.TokenRPC.TokenResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

public class TributeWebhookSignerTest {

  private static final String RECIPIENT_ID = "recipient-1";
  private static final String TOKEN_ID = "token-1";
  private static final String API_KEY = "tribute-api-key";
  private static final byte[] BODY =
    "{\"name\":\"new_donation\",\"payload\":{\"amount\":1500}}".getBytes(
        StandardCharsets.UTF_8
      );

  @Test
  public void acceptsTheHexSignature() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, BODY)))
    );
  }

  @Test
  public void acceptsAnUppercaseHexSignature() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(
        RECIPIENT_ID,
        TOKEN_ID,
        BODY,
        hex(hmac(API_KEY, BODY)).toUpperCase(Locale.ROOT)
      )
    );
  }

  @Test
  public void acceptsABase64Signature() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(
        RECIPIENT_ID,
        TOKEN_ID,
        BODY,
        Base64.getEncoder().encodeToString(hmac(API_KEY, BODY))
      )
    );
  }

  @Test
  public void acceptsAUrlSafeBase64Signature() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(
        RECIPIENT_ID,
        TOKEN_ID,
        BODY,
        Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(hmac(API_KEY, BODY))
      )
    );
  }

  @Test
  public void acceptsASignatureWithSurroundingWhitespace() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(
        RECIPIENT_ID,
        TOKEN_ID,
        BODY,
        "  " + hex(hmac(API_KEY, BODY)) + "\n"
      )
    );
  }

  @Test
  public void rejectsASignatureOfAnotherKey() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.MISMATCH,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac("other-key", BODY)))
    );
  }

  @Test
  public void rejectsASignatureOfAnotherBody() {
    var signer = signerReturning(API_KEY);
    var otherBody = "{\"name\":\"new_donation\"}".getBytes(
      StandardCharsets.UTF_8
    );

    assertEquals(
      TributeWebhookSigner.Result.MISMATCH,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, otherBody)))
    );
  }

  @Test
  public void rejectsAMissingSignature() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.MISSING_SIGNATURE,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, null)
    );
    assertEquals(
      TributeWebhookSigner.Result.MISSING_SIGNATURE,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, "   ")
    );
  }

  @Test
  public void rejectsLegacySettingsWithoutATokenId() {
    var signer = signerReturning(API_KEY);

    assertEquals(
      TributeWebhookSigner.Result.MISSING_TOKEN_ID,
      signer.verify(RECIPIENT_ID, null, BODY, hex(hmac(API_KEY, BODY)))
    );
  }

  @Test
  public void rejectsWhenTheTokenCannotBeResolved() {
    var signer = signerReturning(null);

    assertEquals(
      TributeWebhookSigner.Result.TOKEN_UNAVAILABLE,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, BODY)))
    );
  }

  @Test
  public void rejectsWhenTheTokenRpcFails() {
    var signer = new TributeWebhookSigner(request -> {
      throw new IllegalStateException("broker is down");
    });

    assertEquals(
      TributeWebhookSigner.Result.TOKEN_UNAVAILABLE,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, BODY)))
    );
  }

  @Test
  public void reusesTheResolvedKeyWithinTheCacheTtl() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var signer = new TributeWebhookSigner(
      request -> {
        calls.incrementAndGet();
        return new TokenResponse(API_KEY, "");
      },
      60_000
    );
    var signature = hex(hmac(API_KEY, BODY));

    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature)
    );
    assertEquals(
      TributeWebhookSigner.Result.VERIFIED,
      signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature)
    );
    assertEquals(1, calls.get());
  }

  @Test
  public void resolvesTheKeyAgainAfterTheCacheExpires() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var signer = new TributeWebhookSigner(
      request -> {
        calls.incrementAndGet();
        return new TokenResponse(API_KEY, "");
      },
      0
    );
    var signature = hex(hmac(API_KEY, BODY));

    signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature);
    signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature);

    assertEquals(2, calls.get());
  }

  @Test
  public void doesNotCacheAKeyItCouldNotResolve() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var signer = new TributeWebhookSigner(
      request -> {
        calls.incrementAndGet();
        return new TokenResponse(null, "not found");
      },
      60_000
    );

    signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, BODY)));
    signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, hex(hmac(API_KEY, BODY)));

    assertEquals(2, calls.get());
  }

  @Test
  public void resolvesTheKeyOnceForConcurrentDeliveries() throws Exception {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var started = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var signer = new TributeWebhookSigner(
      request -> {
        calls.incrementAndGet();
        started.countDown();
        try {
          release.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        return new TokenResponse(API_KEY, "");
      },
      60_000
    );
    var signature = hex(hmac(API_KEY, BODY));
    var pool = Executors.newFixedThreadPool(2);
    try {
      var first = pool.submit(() ->
        signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature)
      );
      started.await(5, java.util.concurrent.TimeUnit.SECONDS);
      var second = pool.submit(() ->
        signer.verify(RECIPIENT_ID, TOKEN_ID, BODY, signature)
      );
      Thread.sleep(300);
      release.countDown();
      assertEquals(
        TributeWebhookSigner.Result.VERIFIED,
        first.get(5, java.util.concurrent.TimeUnit.SECONDS)
      );
      assertEquals(
        TributeWebhookSigner.Result.VERIFIED,
        second.get(5, java.util.concurrent.TimeUnit.SECONDS)
      );
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, calls.get());
  }

  private TributeWebhookSigner signerReturning(@Nullable String token) {
    return new TributeWebhookSigner(
      request -> new TokenResponse(token, "")
    );
  }

  private static byte[] hmac(String key, byte[] body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(
        new SecretKeySpec(
          key.getBytes(StandardCharsets.UTF_8),
          "HmacSHA256"
        )
      );
      return mac.doFinal(body);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String hex(byte[] bytes) {
    var hex = new StringBuilder();
    for (var b : bytes) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }
}
