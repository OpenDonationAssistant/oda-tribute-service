package io.github.opendonationassistant.tribute.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.opendonationassistant.EventsListener;
import io.github.opendonationassistant.rabbit.RabbitClient;
import io.github.opendonationassistant.rabbit.TokenRPC;
import io.github.opendonationassistant.rabbit.TokenRPC.TokenResponse;
import io.github.opendonationassistant.tribute.RecipientSettings;
import io.github.opendonationassistant.tribute.RecipientSettingsRepository;
import io.github.opendonationassistant.tribute.command.AddHistoryItemCommand;
import io.github.opendonationassistant.tribute.metrics.TributeMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.type.Argument;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.rabbitmq.event.RabbitConsumerStarted;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;
import org.mockito.ArgumentCaptor;

/**
 * HTTP-level test for {@link TributeWebhook#handleWebhook}.
 *
 * <p>Boots a real Micronaut application context and embedded server, sends the
 * Tribute webhook over HTTP and asserts the response matrix: a handled event is
 * accepted with {@code 200 OK}, converted into an
 * {@link AddHistoryItemCommand} and published to the {@code commands} exchange,
 * while events this service does not handle are acknowledged with {@code 204}
 * so Tribute stops retrying them.
 *
 * <p>RabbitMQ is provisioned by Micronaut Test Resources, so
 * {@link EventsListener} starts for real in the test context. Only the outbound
 * RabbitMQ clients (commands and token RPC) and the recipient settings
 * repository are replaced by mocks.
 */
@MicronautTest
// The JWKS endpoint is only fetched when a JWT has to be validated, so the URL
// can stay unreachable for anonymous webhook requests.
@Property(
  name = "micronaut.security.token.jwt.signatures.jwks.keycloak.url",
  value = "http://localhost:9999/jwks"
)
public class TributeWebhookControllerTest {

  private static final String RECIPIENT_ID = "recipient-1";
  private static final String EVENT_TYPE = "new_donation";
  /** The value recipient-service stores as the Tribute token; Tribute signs with it. */
  private static final String API_KEY = "tribute-api-key";
  private static final String SIGNATURE_HEADER = "trbt-signature";

  /**
   * Micronaut keeps one context for the whole class, so every test has to see
   * the same mock instance; it is reset before each test instead.
   */
  private static final RecipientSettingsRepository SETTINGS_REPOSITORY = mock(
    RecipientSettingsRepository.class
  );

  @Inject
  @Client("/")
  HttpClient client;

  @Inject
  MeterRegistry meterRegistry;

  @Inject
  @Named("commands")
  RabbitClient commandsClient;

  @Inject
  ConsumerStartedRecorder consumerStartedRecorder;

  @MockBean(RecipientSettingsRepository.class)
  RecipientSettingsRepository recipientSettingsRepository() {
    return SETTINGS_REPOSITORY;
  }

  @BeforeEach
  public void resetMocks() {
    reset(SETTINGS_REPOSITORY, commandsClient);
  }

  @Test
  public void startsEventsListenerConsumer() {
    assertTrue(
      consumerStartedRecorder.queues.contains("tribute.events"),
      "the Tribute events consumer should be subscribed, started consumers: " +
        consumerStartedRecorder.queues
    );
  }

  @Test
  public void acceptsDonationAndSendsCommand() {
    when(
      SETTINGS_REPOSITORY.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)
    ).thenReturn(List.of(settings()));

    HttpResponse<Void> response = webhook(donationBody(EVENT_TYPE));

    assertEquals(HttpStatus.OK, response.getStatus());

    var command = ArgumentCaptor.forClass(AddHistoryItemCommand.class);
    verify(commandsClient, timeout(2000)).sendCommand(command.capture());

    var sent = command.getValue();
    assertEquals("tribute:recipient-1:donation:42", sent.paymentId());
    assertEquals("stCarolas", sent.nickname());
    assertEquals(RECIPIENT_ID, sent.recipientId());
    assertEquals(15, sent.amount().getMajor());
    assertEquals(0, sent.amount().getMinor());
    assertEquals("RUB", sent.amount().getCurrency());
    assertEquals("Keep up the great work!", sent.message());
    assertEquals(
      Instant.parse("2026-01-02T03:04:05Z"),
      sent.authorizationTimestamp()
    );
    assertEquals("Tribute", sent.system());
    assertEquals("42", sent.externalId());
    assertEquals(EVENT_TYPE, sent.event());
    assertTrue(sent.triggerAlert());
    assertTrue(sent.triggerReel());
    assertTrue(sent.triggerDonaton());
    assertTrue(sent.addToGoal());
    assertFalse(sent.addToTop());

    assertEquals(1.0, counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, EVENT_TYPE));
    assertEquals(1.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, EVENT_TYPE));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME, EVENT_TYPE));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME, EVENT_TYPE));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, EVENT_TYPE));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_INVALID_METRIC_NAME, EVENT_TYPE));
  }

  @Test
  public void acknowledgesRecipientWithoutSettings() {
    HttpResponse<Void> response = webhook(donationBody("new_subscription"));

    assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
    verify(commandsClient, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(
        TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME,
        TributeMetrics.UNKNOWN
      )
    );
    assertEquals(
      0.0,
      counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, "new_subscription")
    );
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_subscription"));
  }

  @Test
  public void acknowledgesUnknownEventWithoutCommand() {
    when(
      SETTINGS_REPOSITORY.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)
    ).thenReturn(List.of(settings()));

    HttpResponse<Void> response = webhook(donationBody("unknown_event"));

    assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
    verify(commandsClient, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, "unknown_event"));
    assertEquals(1.0, counter(TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME, "unknown_event"));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "unknown_event"));
  }

  @Test
  public void rejectsAWebhookThatIsNotSignedWithTheTokenKey() {
    when(
      SETTINGS_REPOSITORY.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)
    ).thenReturn(List.of(settings()));

    var status = rejectedStatus(donationBody("new_digital_product"), "nope");

    assertEquals(HttpStatus.UNAUTHORIZED, status);
    verify(commandsClient, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(
        TributeMetrics.EVENTS_UNAUTHORIZED_METRIC_NAME,
        TributeMetrics.UNKNOWN
      )
    );
    assertEquals(
      0.0,
      counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_digital_product")
    );
  }

  @Test
  public void rejectsAWebhookWithoutASignature() {
    when(
      SETTINGS_REPOSITORY.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)
    ).thenReturn(List.of(settings()));

    var status = rejectedStatus(donationBody("recurrent_donation"), null);

    assertEquals(HttpStatus.UNAUTHORIZED, status);
    verify(commandsClient, never()).sendCommand(any());
  }

  private HttpStatus rejectedStatus(String body, @Nullable String signature) {
    var request = HttpRequest.POST(
      "/tribute/webhook/" + RECIPIENT_ID,
      body
    ).contentType(MediaType.APPLICATION_JSON);
    if (signature != null) {
      request = request.header(SIGNATURE_HEADER, signature);
    }
    final var signedRequest = request;
    var failure = assertThrows(HttpClientResponseException.class, () ->
      client.toBlocking().exchange(signedRequest, Void.class)
    );
    return failure.getStatus();
  }

  private HttpResponse<Void> webhook(String body) {
    return post(body, signature(body));
  }

  private HttpResponse<Void> post(String body, String signature) {
    return client
      .toBlocking()
      .exchange(
        HttpRequest.POST("/tribute/webhook/" + RECIPIENT_ID, body)
          .contentType(MediaType.APPLICATION_JSON)
          .header(SIGNATURE_HEADER, signature),
        Argument.of(Void.class),
        Argument.STRING
      );
  }

  /** Same scheme Tribute uses: HMAC-SHA256 over the raw body, keyed with the API key. */
  private static String signature(String body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(
        new SecretKeySpec(
          API_KEY.getBytes(StandardCharsets.UTF_8),
          "HmacSHA256"
        )
      );
      var digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
      var hex = new StringBuilder();
      for (var b : digest) {
        hex.append(String.format("%02x", b));
      }
      return hex.toString();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private double counter(String name, String type) {
    return meterRegistry.counter(name, TributeMetrics.TYPE_TAG, type).count();
  }

  private static String donationBody(String eventName) {
    return """
      {
        "name": "%s",
        "created_at": "2026-01-02T03:04:05Z",
        "sent_at": "2026-01-02T03:04:06Z",
        "payload": {
          "donation_request_id": 42,
          "donation_name": "Happy path donation",
          "message": "Keep up the great work!",
          "period": "once",
          "amount": 1500,
          "currency": "RUB",
          "anonymously": false,
          "web_app_link": "https://tribute.example.com/d/42",
          "email": "donor@example.com",
          "trb_user_id": "trb-1",
          "telegram_user_id": 12345,
          "telegram_username": "stCarolas"
        }
      }
      """.formatted(eventName);
  }

  /**
   * Records the RabbitMQ consumers started by the context. The listener is
   * created eagerly at startup, before the test methods run, so this bean is
   * looked up as an {@link ApplicationEventListener} while the context starts.
   */
  @Singleton
  static class ConsumerStartedRecorder
    implements ApplicationEventListener<RabbitConsumerStarted> {

    final List<String> queues = new CopyOnWriteArrayList<>();

    @Override
    public void onApplicationEvent(RabbitConsumerStarted event) {
      queues.add(event.getQueue());
    }
  }

  /**
   * Replaces the outbound commands client with a mock so the test can capture
   * the published command. A factory-based replacement is used instead of
   * {@code @MockBean} because the latter keeps resolving the original
   * {@link RabbitClient}'s {@code ChannelPool} argument, which opens a second
   * broker connection while the test runs.
   */
  @Factory
  static class TestCommandsClientFactory {

    private final RabbitClient commandsClient = mock(RabbitClient.class);

    @Singleton
    @Named("commands")
    @Replaces(value = RabbitClient.class, named = "commands")
    RabbitClient commandsClient() {
      return commandsClient;
    }
  }

  /**
   * Replaces the declarative token RPC with a stub that returns the Tribute API key, so signature
   * verification does not depend on recipient-service answering over RabbitMQ.
   */
  @Factory
  static class TestTokenRpcFactory {

    @Singleton
    @Replaces(TokenRPC.class)
    TokenRPC tokenRPC() {
      return request -> new TokenResponse(API_KEY, "");
    }
  }

  private static RecipientSettings settings() {
    return new RecipientSettings(
      "id",
      RECIPIENT_ID,
      "token-1",
      true, // enabled
      false, // deleted
      true, // handleDonations
      true, // handleSubscriptions
      true, // handlePurchases
      true, // triggerAlerts
      true, // triggerDonaton
      true, // triggerReel
      true, // addToGoal
      false, // countInTop: proves flags are taken from the recipient settings
      true, // subscriptionsTriggerAlerts
      true, // subscriptionsTriggerDonaton
      true, // subscriptionsTriggerReel
      true, // subscriptionsAddToGoal
      true, // subscriptionsCountInTop
      true, // purchasesTriggerAlerts
      true, // purchasesTriggerDonaton
      true, // purchasesTriggerReel
      true, // purchasesAddToGoal
      true // purchasesCountInTop
    );
  }
}
