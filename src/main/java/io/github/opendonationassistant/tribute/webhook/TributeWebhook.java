package io.github.opendonationassistant.tribute.webhook;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.opendonationassistant.commons.Amount;
import io.github.opendonationassistant.commons.logging.ODALogger;
import io.github.opendonationassistant.rabbit.RabbitClient;
import io.github.opendonationassistant.tribute.RecipientSettings;
import io.github.opendonationassistant.tribute.RecipientSettingsRepository;
import io.github.opendonationassistant.tribute.command.AddHistoryItemCommand;
import io.github.opendonationassistant.tribute.metrics.TributeMetrics;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

@Controller
public class TributeWebhook {

  private static final String SYSTEM = "Tribute";
  private static final String HISTORY_EVENT_TYPE = "payment";
  private static final String PAYMENT_ID_PREFIX = "tribute";
  private static final String ANONYMOUS = "Anonymous";
  private static final String SIGNATURE_HEADER = "trbt-signature";

  private final ODALogger log = new ODALogger(this);
  private final RabbitClient commandsFacade;
  private final ObjectMapper objectMapper;
  private final RecipientSettingsRepository settingsRepository;
  private final TributeMetrics metrics;
  private final TributeWebhookSigner signer;

  @Inject
  public TributeWebhook(
    @Named("commands") RabbitClient commandsFacade,
    RecipientSettingsRepository settingsRepository,
    ObjectMapper objectMapper,
    TributeMetrics metrics,
    TributeWebhookSigner signer
  ) {
    this.commandsFacade = commandsFacade;
    this.objectMapper = objectMapper;
    this.settingsRepository = settingsRepository;
    this.metrics = metrics;
    this.signer = signer;
  }

  @Post("/tribute/webhook/{recipientId}")
  @Secured(SecurityRule.IS_ANONYMOUS)
  @ExecuteOn(TaskExecutors.BLOCKING)
  public HttpResponse<Void> handleWebhook(
    @PathVariable String recipientId,
    @Body byte[] body,
    @Header(name = SIGNATURE_HEADER) @Nullable String signature
  ) {
    return process(recipientId, body, signature);
  }

  private HttpResponse<Void> process(
    String recipientId,
    byte[] body,
    @Nullable String signature
  ) {
    final TributePayload payload;
    try {
      payload = objectMapper.readValue(body, TributePayload.class);
    } catch (IOException | RuntimeException e) {
      metrics.eventInvalid(null);
      log.warn(
        "Unparsable tribute webhook",
        Map.of(
          "recipientId",
          recipientId,
          "reason",
          String.valueOf(e.getMessage()),
          "error",
          e.getClass().getSimpleName()
        )
      );
      return HttpResponse.badRequest();
    }
    if (payload == null) {
      metrics.eventInvalid(null);
      log.warn("Empty tribute webhook", Map.of("recipientId", recipientId));
      return HttpResponse.badRequest();
    }
    var settingsRows = settingsRepository.findByRecipientIdOrderByIdDesc(
      recipientId
    );
    if (settingsRows.isEmpty()) {
      metrics.eventNoSettings(TributeMetrics.UNKNOWN);
      return HttpResponse.noContent();
    }
    var activeSettings = settingsRows
      .stream()
      .filter(it -> it.enabled() && !it.deleted())
      .findFirst();
    if (activeSettings.isEmpty()) {
      log.debug(
        "Ignoring webhook of a disabled tribute token",
        Map.of(
          "recipientId",
          recipientId,
          "name",
          String.valueOf(payload.name())
        )
      );
      metrics.eventDisabled(TributeMetrics.UNKNOWN);
      return HttpResponse.noContent();
    }
    var recipientSettings = activeSettings.get();
    // Fail closed: an unverifiable delivery is never trusted, whatever the reason.
    var verification = signer.verify(
      recipientId,
      recipientSettings.tokenId(),
      body,
      signature
    );
    if (verification != TributeWebhookSigner.Result.VERIFIED) {
      log.warn(
        "Rejected tribute webhook",
        Map.of(
          "recipientId",
          recipientId,
          "name",
          String.valueOf(payload.name()),
          "tokenId",
          String.valueOf(recipientSettings.tokenId()),
          "reason",
          verification.name()
        )
      );
      metrics.eventUnauthorized(TributeMetrics.UNKNOWN);
      return HttpResponse.unauthorized();
    }
    metrics.eventReceived(payload.name());
    log.info(
      "Received tribute webhook",
      Map.of(
        "recipientId",
        recipientId,
        "name",
        String.valueOf(payload.name()),
        "created_at",
        String.valueOf(payload.createdAt())
      )
    );
    var event = RevenueEvent.of(payload.name());
    if (event == null) {
      log.warn(
        "Unhandled tribute event",
        Map.of("name", String.valueOf(payload.name()))
      );
      metrics.eventUnhandled(payload.name());
      return HttpResponse.noContent();
    }
    if (!event.handledBy(recipientSettings)) {
      metrics.eventDisabled(payload.name());
      return HttpResponse.noContent();
    }
    final AddHistoryItemCommand command;
    try {
      command = convert(recipientId, event, payload, recipientSettings);
    } catch (RuntimeException e) {
      log.warn(
        "Invalid tribute payload",
        Map.of(
          "name",
          String.valueOf(payload.name()),
          "recipientId",
          recipientId,
          "reason",
          String.valueOf(e.getMessage()),
          "error",
          e.getClass().getSimpleName(),
          "payload",
          payload.payload()
        )
      );
      metrics.eventInvalid(payload.name());
      return HttpResponse.badRequest();
    }
    metrics.eventHandled(payload.name());
    commandsFacade.sendCommand(command);
    return HttpResponse.ok();
  }

  private AddHistoryItemCommand convert(
    String recipientId,
    RevenueEvent event,
    TributePayload body,
    RecipientSettings settings
  ) {
    return switch (event) {
      case NEW_DONATION, RECURRENT_DONATION -> convertDonation(
        recipientId,
        event,
        body,
        settings
      );
      case NEW_SUBSCRIPTION, RENEWED_SUBSCRIPTION -> convertSubscription(
        recipientId,
        event,
        body,
        settings
      );
      case NEW_DIGITAL_PRODUCT -> convertPurchase(
        recipientId,
        event,
        body,
        settings
      );
    };
  }

  private AddHistoryItemCommand convertDonation(
    String recipientId,
    RevenueEvent event,
    TributePayload body,
    RecipientSettings settings
  ) {
    var p = parse(body, TributeDonationPayload.class);
    var rawId = String.valueOf(
      require(p.donationRequestId(), "donation_request_id")
    );
    // Recurring charges reuse the donation request id, the charge timestamp
    // keeps them apart while a retried webhook stays idempotent.
    var uniqueId = event == RevenueEvent.RECURRENT_DONATION
      ? rawId + "-" + body.createdAt().getEpochSecond()
      : rawId;
    return command(
      paymentId(recipientId, event, uniqueId),
      rawId,
      recipientId,
      amount(p.amount(), p.currency()),
      nickname(p.anonymously(), p.telegramUsername(), p.trbUserId()),
      text(p.message()),
      body,
      settings.triggerAlerts(),
      settings.triggerReel(),
      settings.triggerDonaton(),
      settings.addToGoal(),
      settings.countInTop()
    );
  }

  private AddHistoryItemCommand convertSubscription(
    String recipientId,
    RevenueEvent event,
    TributePayload body,
    RecipientSettings settings
  ) {
    var p = parse(body, TributeSubscriptionPayload.class);
    // The period id changes on every renewal, so it distinguishes the charges.
    var rawId =
      require(p.subscriptionId(), "subscription_id") +
      "-" +
      require(p.periodId(), "period_id");
    return command(
      paymentId(recipientId, event, rawId),
      rawId,
      recipientId,
      // price is the gross amount paid, amount there is net of the commission.
      amount(p.price(), p.currency()),
      nickname(p.anonymously(), p.telegramUsername(), p.trbUserId()),
      text(p.subscriptionName()),
      body,
      settings.subscriptionsTriggerAlerts(),
      settings.subscriptionsTriggerReel(),
      settings.subscriptionsTriggerDonaton(),
      settings.subscriptionsAddToGoal(),
      settings.subscriptionsCountInTop()
    );
  }

  private AddHistoryItemCommand convertPurchase(
    String recipientId,
    RevenueEvent event,
    TributePayload body,
    RecipientSettings settings
  ) {
    var p = parse(body, TributeDigitalProductPayload.class);
    var rawId = String.valueOf(require(p.purchaseId(), "purchase_id"));
    return command(
      paymentId(recipientId, event, rawId),
      rawId,
      recipientId,
      amount(p.amount(), p.currency()),
      nickname(p.anonymously(), p.telegramUsername(), p.trbUserId()),
      text(p.productName()),
      body,
      settings.purchasesTriggerAlerts(),
      settings.purchasesTriggerReel(),
      settings.purchasesTriggerDonaton(),
      settings.purchasesAddToGoal(),
      settings.purchasesCountInTop()
    );
  }

  private AddHistoryItemCommand command(
    String paymentId,
    String externalId,
    String recipientId,
    Amount amount,
    String nickname,
    String message,
    TributePayload body,
    boolean triggerAlert,
    boolean triggerReel,
    boolean triggerDonaton,
    boolean addToGoal,
    boolean addToTop
  ) {
    return new AddHistoryItemCommand(
      paymentId,
      nickname,
      recipientId,
      amount,
      message,
      body.createdAt(),
      SYSTEM,
      externalId,
      List.of(),
      List.of(),
      List.of(),
      List.of(),
      List.of(),
      null,
      null,
      HISTORY_EVENT_TYPE,
      null,
      null,
      null,
      triggerAlert,
      triggerReel,
      triggerDonaton,
      addToGoal,
      addToTop
    );
  }

  private <T> T parse(TributePayload body, Class<T> type) {
    try {
      final T parsed = objectMapper.readValueFromTree(body.payload(), type);
      if (parsed == null) {
        throw new IllegalArgumentException("payload is empty");
      }
      return parsed;
    } catch (IOException e) {
      throw new IllegalArgumentException("payload cannot be parsed", e);
    }
  }

  private static Amount amount(
    @Nullable Long units,
    @Nullable String currency
  ) {
    if (currency == null || currency.isBlank()) {
      throw new IllegalArgumentException("currency is missing");
    }
    if (units == null || units <= 0) {
      throw new IllegalArgumentException("amount is missing or not positive");
    }
    return new Amount(
      (int) Math.floorDiv(units, 100L),
      (int) Math.floorMod(units, 100L),
      currency.toUpperCase(Locale.ROOT)
    );
  }

  /**
   * Tribute identifies a donor by the telegram username, by the tribute account
   * or not at all (anonymous donations carry neither). `anonymously` wins over
   * both: the donor asked not to be named, and the nickname is shown on public
   * overlays.
   */
  private static String nickname(
    @Nullable Boolean anonymously,
    @Nullable String telegramUsername,
    @Nullable String trbUserId
  ) {
    if (Boolean.TRUE.equals(anonymously)) {
      return ANONYMOUS;
    }
    if (telegramUsername != null) {
      var username = telegramUsername.trim();
      if (username.startsWith("@")) {
        username = username.substring(1);
      }
      if (!username.isBlank()) {
        return username;
      }
    }
    if (trbUserId != null && !trbUserId.isBlank()) {
      return trbUserId.trim();
    }
    return ANONYMOUS;
  }

  private static String text(@Nullable String value) {
    return value == null ? "" : value.trim();
  }

  private static int require(@Nullable Integer value, String field) {
    if (value == null) {
      throw new IllegalArgumentException(field + " is missing");
    }
    return value;
  }

  /**
   * The history service dedupes on the payment id with a global lookup, so it
   * must never be a bare Tribute id: those collide between recipients.
   */
  private static String paymentId(
    String recipientId,
    RevenueEvent event,
    String uniqueId
  ) {
    return String.join(
      ":",
      PAYMENT_ID_PREFIX,
      recipientId,
      event.paymentKind(),
      uniqueId
    );
  }

  /** Revenue events of Tribute and how they map onto the recipient settings. */
  private enum RevenueEvent {
    NEW_DONATION("new_donation", "donation"),
    RECURRENT_DONATION("recurrent_donation", "recurrent"),
    NEW_SUBSCRIPTION("new_subscription", "subscription"),
    RENEWED_SUBSCRIPTION("renewed_subscription", "subscription"),
    NEW_DIGITAL_PRODUCT("new_digital_product", "purchase");

    private final String eventName;
    private final String paymentKind;

    RevenueEvent(String eventName, String paymentKind) {
      this.eventName = eventName;
      this.paymentKind = paymentKind;
    }

    String paymentKind() {
      return paymentKind;
    }

    static @Nullable RevenueEvent of(@Nullable String name) {
      for (var event : values()) {
        if (event.eventName.equals(name)) {
          return event;
        }
      }
      return null;
    }

    boolean handledBy(RecipientSettings settings) {
      return switch (this) {
        case NEW_DONATION, RECURRENT_DONATION -> settings.handleDonations();
        case NEW_SUBSCRIPTION,
          RENEWED_SUBSCRIPTION -> settings.handleSubscriptions();
        case NEW_DIGITAL_PRODUCT -> settings.handlePurchases();
      };
    }
  }

  @Serdeable
  public static record TributePayload(
    String name,
    @JsonProperty("created_at") Instant createdAt,
    @JsonProperty("sent_at") @Nullable Instant sentAt,
    JsonNode payload
  ) {}

  @Serdeable
  public static record TributeDonationPayload(
    @JsonProperty("donation_request_id") @Nullable Integer donationRequestId,
    @JsonProperty("donation_name") @Nullable String donationName,
    @Nullable String message,
    @Nullable String period,
    @Nullable Long amount,
    @Nullable String currency,
    @Nullable Boolean anonymously,
    @JsonProperty("web_app_link") @Nullable String webAppLink,
    @Nullable String email,
    @JsonProperty("trb_user_id") @Nullable String trbUserId,
    @JsonProperty("telegram_user_id") @Nullable Long telegramUserId,
    @JsonProperty("telegram_username") @Nullable String telegramUsername
  ) {}

  @Serdeable
  public static record TributeSubscriptionPayload(
    @JsonProperty("subscription_name") @Nullable String subscriptionName,
    @JsonProperty("subscription_id") @Nullable Integer subscriptionId,
    @JsonProperty("period_id") @Nullable Integer periodId,
    @Nullable String period,
    @Nullable String type,
    @Nullable Long price,
    @Nullable Long amount,
    @Nullable String currency,
    @Nullable Boolean anonymously,
    @JsonProperty("trb_user_id") @Nullable String trbUserId,
    @JsonProperty("telegram_user_id") @Nullable Long telegramUserId,
    @JsonProperty("telegram_username") @Nullable String telegramUsername,
    @JsonProperty("channel_id") @Nullable Long channelId,
    @JsonProperty("channel_name") @Nullable String channelName,
    @JsonProperty("expires_at") @Nullable Instant expiresAt
  ) {}

  @Serdeable
  public static record TributeDigitalProductPayload(
    @JsonProperty("product_id") @Nullable Integer productId,
    @JsonProperty("product_name") @Nullable String productName,
    @Nullable Long amount,
    @Nullable String currency,
    @JsonProperty("purchase_id") @Nullable Integer purchaseId,
    @JsonProperty("transaction_id") @Nullable Integer transactionId,
    @JsonProperty("purchase_created_at") @Nullable Instant purchaseCreatedAt,
    @Nullable Boolean anonymously,
    @JsonProperty("trb_user_id") @Nullable String trbUserId,
    @JsonProperty("telegram_user_id") @Nullable Long telegramUserId,
    @JsonProperty("telegram_username") @Nullable String telegramUsername
  ) {}
}
