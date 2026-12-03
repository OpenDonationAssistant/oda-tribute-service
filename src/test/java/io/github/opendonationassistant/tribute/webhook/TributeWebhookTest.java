package io.github.opendonationassistant.tribute.webhook;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.opendonationassistant.rabbit.RabbitClient;
import io.github.opendonationassistant.tribute.RecipientSettings;
import io.github.opendonationassistant.tribute.RecipientSettingsRepository;
import io.github.opendonationassistant.tribute.command.AddHistoryItemCommand;
import io.github.opendonationassistant.tribute.metrics.TributeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class TributeWebhookTest {

  private static final String RECIPIENT_ID = "recipient-1";
  private static final Instant CREATED_AT = Instant.parse(
    "2026-01-02T03:04:05Z"
  );

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final TributeMetrics metrics = new TributeMetrics(registry);
  private final RabbitClient commands = mock(RabbitClient.class);
  private final RecipientSettingsRepository repository = mock(
    RecipientSettingsRepository.class
  );
  private final TributeWebhookSigner signer = mock(TributeWebhookSigner.class);
  private final TributeWebhook webhook = new TributeWebhook(
    commands,
    repository,
    objectMapper(),
    metrics,
    signer
  );

  private static io.micronaut.serde.ObjectMapper objectMapper() {
    return io.micronaut.serde.ObjectMapper.getDefault();
  }

  @BeforeEach
  public void acceptSignatures() {
    when(signer.verify(any(), any(), any(), any())).thenReturn(
      TributeWebhookSigner.Result.VERIFIED
    );
  }

  @Test
  public void handlesDonation() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(donation("new_donation", "@stCarolas"));

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals("tribute:recipient-1:donation:101", command.paymentId());
    assertEquals("101", command.externalId());
    assertEquals("stCarolas", command.nickname());
    assertEquals(RECIPIENT_ID, command.recipientId());
    assertEquals(15, command.amount().getMajor());
    assertEquals(0, command.amount().getMinor());
    assertEquals("RUB", command.amount().getCurrency());
    assertEquals("Keep up the great work!", command.message());
    assertEquals(CREATED_AT, command.authorizationTimestamp());
    assertEquals("Tribute", command.system());
    assertEquals("payment", command.event());
    assertTrue(command.triggerAlert());
    assertFalse(command.triggerReel());
    assertTrue(command.triggerDonaton());
    assertTrue(command.addToGoal());
    assertFalse(command.addToTop());
    assertTrue(command.attachments().isEmpty());
    assertTrue(command.links().isEmpty());
    assertTrue(command.goals().isEmpty());
    assertTrue(command.reelResults().isEmpty());
    assertTrue(command.actions().isEmpty());
    assertNull(command.alertMedia());
    assertNull(command.vote());
    assertNull(command.count());
    assertNull(command.level());
    assertNull(command.levelName());
    assertOnlyReceivedAndHandled("new_donation");
  }

  @Test
  public void handlesRecurrentDonationWithChargeTimestamp() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(donation("recurrent_donation", "stCarolas"));

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals(
      "tribute:recipient-1:recurrent:101-" + CREATED_AT.getEpochSecond(),
      command.paymentId()
    );
    assertEquals("101", command.externalId());
    assertEquals("payment", command.event());
    assertOnlyReceivedAndHandled("recurrent_donation");
  }

  @Test
  public void handlesSubscriptionWithGrossPrice() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(subscription("new_subscription"));

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals("tribute:recipient-1:subscription:555-7", command.paymentId());
    assertEquals("555-7", command.externalId());
    assertEquals("Gold", command.message());
    assertEquals("subscriber", command.nickname());
    // price is the gross amount, amount is net of the commission
    assertEquals(25, command.amount().getMajor());
    assertEquals(0, command.amount().getMinor());
    assertEquals("EUR", command.amount().getCurrency());
    assertEquals("payment", command.event());
    assertTrue(command.triggerAlert());
    assertTrue(command.triggerReel());
    assertFalse(command.triggerDonaton());
    assertFalse(command.addToGoal());
    assertTrue(command.addToTop());
    assertOnlyReceivedAndHandled("new_subscription");
  }

  @Test
  public void handlesRenewedSubscription() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(subscription("renewed_subscription"));

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals("tribute:recipient-1:subscription:555-7", command.paymentId());
    assertEquals("payment", command.event());
    assertOnlyReceivedAndHandled("renewed_subscription");
  }

  @Test
  public void handlesDigitalProduct() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(digitalProduct());

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals("tribute:recipient-1:purchase:9001", command.paymentId());
    assertEquals("9001", command.externalId());
    assertEquals("Sticker pack", command.message());
    assertEquals("buyer", command.nickname());
    assertEquals(30, command.amount().getMajor());
    assertEquals(0, command.amount().getMinor());
    assertEquals("USD", command.amount().getCurrency());
    assertEquals("payment", command.event());
    assertFalse(command.triggerAlert());
    assertFalse(command.triggerReel());
    assertTrue(command.triggerDonaton());
    assertTrue(command.addToGoal());
    assertFalse(command.addToTop());
    assertOnlyReceivedAndHandled("new_digital_product");
  }

  @Test
  public void dropsDonationWhenTheGroupIsNotHandled() throws Exception {
    givenSettings(
      RECIPIENT_ID,
      settings(RECIPIENT_ID, false, true, false)
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, "new_donation"));
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, "new_donation")
    );
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void dropsWebhookOfADisabledToken() throws Exception {
    givenSettings(
      RECIPIENT_ID,
      settings(RECIPIENT_ID, true, false, false)
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, TributeMetrics.UNKNOWN)
    );
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void dropsWebhookOfADeletedToken() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID, true, true, true));

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, TributeMetrics.UNKNOWN)
    );
  }

  @Test
  public void usesTheNewestActiveSettingsRowOfARecipient() throws Exception {
    var older = settings(RECIPIENT_ID, true, true, false);
    var newest = settings(RECIPIENT_ID, true, false, true);
    when(repository.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)).thenReturn(
      List.of(newest, older)
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(200, response.getStatus().getCode());
    verify(commands).sendCommand(any(AddHistoryItemCommand.class));
    assertEquals(1.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void dropsTheWebhookWhenEverySettingsRowIsDisabled() throws Exception {
    when(repository.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)).thenReturn(
      List.of(
        settings(RECIPIENT_ID, true, false, false),
        settings(RECIPIENT_ID, true, true, true)
      )
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, TributeMetrics.UNKNOWN)
    );
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void answersNoContentWithoutSettings() throws Exception {
    when(repository.findByRecipientIdOrderByIdDesc(RECIPIENT_ID)).thenReturn(
      List.of()
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME, TributeMetrics.UNKNOWN)
    );
    assertEquals(
      0.0,
      counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, "new_donation")
    );
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void answersNoContentForANonRevenueEvent() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "cancelled_subscription",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {"subscription_id": 555, "period_id": 7}
        }
        """
      )
    );

    assertEquals(204, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME, "cancelled_subscription"));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "cancelled_subscription"));
  }

  @Test
  public void answersBadRequestWhenThePayloadCannotBeParsed()
    throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "donation_request_id": 101,
            "amount": "not-a-number",
            "currency": "rub"
          }
        }
        """
      )
    );

    assertEquals(400, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_INVALID_METRIC_NAME, "new_donation"));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation"));
  }

  @Test
  public void answersBadRequestForABlankCurrency() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "donation_request_id": 101,
            "amount": 1500,
            "currency": "  ",
            "telegram_username": "stCarolas"
          }
        }
        """
      )
    );

    assertEquals(400, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_INVALID_METRIC_NAME, "new_donation"));
  }

  @Test
  public void answersBadRequestForANonPositiveAmount() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "donation_request_id": 101,
            "amount": 0,
            "currency": "rub"
          }
        }
        """
      )
    );

    assertEquals(400, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(1.0, counter(TributeMetrics.EVENTS_INVALID_METRIC_NAME, "new_donation"));
  }

  @Test
  public void usesDifferentPaymentIdsForRecipientsWithTheSameTributeId()
    throws Exception {
    when(repository.findByRecipientIdOrderByIdDesc(any())).thenAnswer(
      invocation -> List.of(settings(invocation.getArgument(0)))
    );

    assertEquals(
      200,
      webhook
        .handleWebhook(
          "recipient-1",
          donation("new_donation", "stCarolas"),
          "trbt-signature-test"
        )
        .getStatus()
        .getCode()
    );
    assertEquals(
      200,
      webhook
        .handleWebhook(
          "recipient-2",
          donation("new_donation", "stCarolas"),
          "trbt-signature-test"
        )
        .getStatus()
        .getCode()
    );

    var captor = ArgumentCaptor.forClass(AddHistoryItemCommand.class);
    verify(commands, times(2)).sendCommand(captor.capture());
    var paymentIds = captor.getAllValues().stream()
      .map(AddHistoryItemCommand::paymentId)
      .toList();
    assertEquals("tribute:recipient-1:donation:101", paymentIds.get(0));
    assertEquals("tribute:recipient-2:donation:101", paymentIds.get(1));
    assertNotEquals(paymentIds.get(0), paymentIds.get(1));
  }

  @Test
  public void anonymouslyFlagWinsOverTheDonorIdentity() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "donation_request_id": 101,
            "message": "anonymous donation",
            "amount": 1500,
            "currency": "rub",
            "anonymously": true,
            "telegram_username": "durov",
            "trb_user_id": "W-15408"
          }
        }
        """
      )
    );

    assertEquals(200, response.getStatus().getCode());
    assertEquals("Anonymous", sentCommand().nickname());
  }

  @Test
  public void anonymouslyFlagAlsoAppliesToSubscriptions() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_subscription",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "subscription_name": "Gold",
            "subscription_id": 555,
            "period_id": 7,
            "period": "month",
            "type": "regular",
            "price": 2500,
            "amount": 2000,
            "currency": "eur",
            "anonymously": true,
            "trb_user_id": "trb-2",
            "telegram_username": "subscriber",
            "channel_id": 777,
            "channel_name": "tribute channel",
            "expires_at": "2026-02-02T03:04:05Z"
          }
        }
        """
      )
    );

    assertEquals(200, response.getStatus().getCode());
    assertEquals("Anonymous", sentCommand().nickname());
  }

  @Test
  public void fallsBackToTheTributeUserIdAsNickname() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "payload": {
            "donation_request_id": 101,
            "amount": 1500,
            "currency": "rub",
            "trb_user_id": "trb-1"
          }
        }
        """
      )
    );

    assertEquals(200, response.getStatus().getCode());
    assertEquals("trb-1", sentCommand().nickname());
  }

  @Test
  public void parsesPayloadWithUnknownFields() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));

    var response = send(
      payload(
        """
        {
          "name": "new_donation",
          "created_at": "2026-01-02T03:04:05Z",
          "sent_at": "2026-01-02T03:04:06Z",
          "payload": {
            "donation_request_id": 101,
            "donation_name": "Happy donation",
            "message": "Hello!",
            "period": "once",
            "amount": 1500,
            "currency": "rub",
            "anonymously": false,
            "web_app_link": "https://tribute.example.com/d/101",
            "email": "donor@example.com",
            "user_id": 555,
            "telegram_user_id": 12345,
            "telegram_username": "stCarolas",
            "some_future_field": {"nested": true}
          }
        }
        """
      )
    );

    assertEquals(200, response.getStatus().getCode());
    var command = sentCommand();
    assertEquals("stCarolas", command.nickname());
    assertEquals("tribute:recipient-1:donation:101", command.paymentId());
  }

  @Test
  public void rejectsUnverifiableDeliveries() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));
    when(signer.verify(any(), any(), any(), any())).thenReturn(
      TributeWebhookSigner.Result.MISMATCH
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(401, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(
        TributeMetrics.EVENTS_UNAUTHORIZED_METRIC_NAME,
        TributeMetrics.UNKNOWN
      )
    );
    assertEquals(
      0.0,
      counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation")
    );
    // A rejected delivery must not create a name-tagged counter: it is unauthenticated input.
    assertNull(
      registry
        .find(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME)
        .tag(TributeMetrics.TYPE_TAG, "new_donation")
        .counter()
    );
  }

  @Test
  public void rejectsBeforeApplyingTheEventGate() throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID, false, true, false));
    when(signer.verify(any(), any(), any(), any())).thenReturn(
      TributeWebhookSigner.Result.MISMATCH
    );

    var response = send(donation("new_donation", "stCarolas"));

    assertEquals(401, response.getStatus().getCode());
    verify(commands, never()).sendCommand(any());
    assertEquals(
      1.0,
      counter(
        TributeMetrics.EVENTS_UNAUTHORIZED_METRIC_NAME,
        TributeMetrics.UNKNOWN
      )
    );
    assertEquals(
      0.0,
      counter(
        TributeMetrics.EVENTS_DISABLED_METRIC_NAME,
        TributeMetrics.UNKNOWN
      )
    );
  }

  @Test
  public void verifiesTheRawBodyAgainstTheTokenOfTheActiveSettingRow()
    throws Exception {
    givenSettings(RECIPIENT_ID, settings(RECIPIENT_ID));
    var body = donation("new_donation", "stCarolas");

    send(body);

    var bodyCaptor = ArgumentCaptor.forClass(byte[].class);
    verify(signer).verify(
      eq(RECIPIENT_ID),
      eq("token-1"),
      bodyCaptor.capture(),
      eq("trbt-signature-test")
    );
    assertArrayEquals(body, bodyCaptor.getValue());
    assertEquals(
      1.0,
      counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, "new_donation")
    );
  }

  private HttpResponse<Void> send(byte[] body) {
    return webhook.handleWebhook(RECIPIENT_ID, body, "trbt-signature-test");
  }

  private void givenSettings(
    String recipientId,
    RecipientSettings settings
  ) {
    when(repository.findByRecipientIdOrderByIdDesc(recipientId)).thenReturn(
      List.of(settings)
    );
  }

  private AddHistoryItemCommand sentCommand() {
    var captor = ArgumentCaptor.forClass(AddHistoryItemCommand.class);
    verify(commands).sendCommand(captor.capture());
    return captor.getValue();
  }

  private byte[] payload(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  private byte[] donation(String name, String telegramUsername) {
    return payload(
      """
      {
        "name": "%s",
        "created_at": "2026-01-02T03:04:05Z",
        "sent_at": "2026-01-02T03:04:06Z",
        "payload": {
          "donation_request_id": 101,
          "donation_name": "Happy donation",
          "message": "  Keep up the great work!  ",
          "period": "once",
          "amount": 1500,
          "currency": "rub",
          "anonymously": false,
          "web_app_link": "https://tribute.example.com/d/101",
          "email": "donor@example.com",
          "trb_user_id": "trb-1",
          "telegram_user_id": 12345,
          "telegram_username": "%s"
        }
      }
      """.formatted(name, telegramUsername)
    );
  }

  private byte[] subscription(String name) {
    return payload(
      """
      {
        "name": "%s",
        "created_at": "2026-01-02T03:04:05Z",
        "payload": {
          "subscription_name": "Gold",
          "subscription_id": 555,
          "period_id": 7,
          "period": "month",
          "type": "regular",
          "price": 2500,
          "amount": 2000,
          "currency": "eur",
          "trb_user_id": "trb-2",
          "telegram_user_id": 999,
          "telegram_username": "subscriber",
          "channel_id": 777,
          "channel_name": "tribute channel",
          "expires_at": "2026-02-02T03:04:05Z"
        }
      }
      """.formatted(name)
    );
  }

  private byte[] digitalProduct() {
    return payload(
      """
      {
        "name": "new_digital_product",
        "created_at": "2026-01-02T03:04:05Z",
        "payload": {
          "product_id": 3,
          "product_name": "Sticker pack",
          "amount": 3000,
          "currency": "usd",
          "purchase_id": 9001,
          "transaction_id": 1,
          "purchase_created_at": "2026-01-02T03:04:05Z",
          "trb_user_id": "trb-3",
          "telegram_user_id": 1000,
          "telegram_username": "buyer"
        }
      }
      """
    );
  }

  private double counter(String name, String type) {
    return registry.counter(name, TributeMetrics.TYPE_TAG, type).count();
  }

  private void assertOnlyReceivedAndHandled(String type) {
    assertEquals(1.0, counter(TributeMetrics.EVENTS_RECEIVED_METRIC_NAME, type));
    assertEquals(1.0, counter(TributeMetrics.EVENTS_HANDLED_METRIC_NAME, type));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME, type));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME, type));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_DISABLED_METRIC_NAME, type));
    assertEquals(0.0, counter(TributeMetrics.EVENTS_INVALID_METRIC_NAME, type));
  }

  private static RecipientSettings settings(String recipientId) {
    return settings(recipientId, true, true, false);
  }

  private static RecipientSettings settings(
    String recipientId,
    boolean handleDonations,
    boolean enabled,
    boolean deleted
  ) {
    return new RecipientSettings(
      "settings-id",
      recipientId,
      "token-1",
      enabled,
      deleted,
      handleDonations, // handleDonations
      true, // handleSubscriptions
      true, // handlePurchases
      true, // triggerAlerts
      true, // triggerDonaton
      false, // triggerReel
      true, // addToGoal
      false, // countInTop
      true, // subscriptionsTriggerAlerts
      false, // subscriptionsTriggerDonaton
      true, // subscriptionsTriggerReel
      false, // subscriptionsAddToGoal
      true, // subscriptionsCountInTop
      false, // purchasesTriggerAlerts
      true, // purchasesTriggerDonaton
      false, // purchasesTriggerReel
      true, // purchasesAddToGoal
      false // purchasesCountInTop
    );
  }
}
