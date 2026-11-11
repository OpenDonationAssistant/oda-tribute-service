package io.github.opendonationassistant.tribute.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.opendonationassistant.rabbit.RabbitClient;
import io.github.opendonationassistant.tribute.RecipientSettings;
import io.github.opendonationassistant.tribute.RecipientSettingsRepository;
import io.github.opendonationassistant.tribute.command.AddHistoryItemCommand;
import io.github.opendonationassistant.tribute.metrics.TributeMetrics;
import io.github.opendonationassistant.tribute.webhook.TributeWebhook.TributeDonationPayload;
import io.github.opendonationassistant.tribute.webhook.TributeWebhook.TributePayload;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.http.HttpResponse;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class TributeWebhookTest {

  SimpleMeterRegistry registry = new SimpleMeterRegistry();
  TributeMetrics metrics = new TributeMetrics(registry);
  RabbitClient rabbit = mock(RabbitClient.class);
  RecipientSettingsRepository repository = mock(
    RecipientSettingsRepository.class
  );
  ObjectMapper mapper = mock(ObjectMapper.class);
  TributeWebhook webhook = new TributeWebhook(
    rabbit,
    repository,
    mapper,
    metrics
  );

  @Test
  public void countsReceivedAndHandledDonationEvent() throws Exception {
    when(repository.findByRecipientId(anyString())).thenReturn(
      List.of(settings())
    );
    when(
      mapper.readValueFromTree(
        any(JsonNode.class),
        eq(TributeDonationPayload.class)
      )
    ).thenReturn(donationPayload());

    HttpResponse<Void> response = webhook
      .handleWebhook("recipient-1", payload("new_donation"))
      .join();

    assertEquals(200, response.getStatus().getCode());

    verify(rabbit).sendCommand(any(AddHistoryItemCommand.class));

    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_RECEIVED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_HANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_INVALID_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
  }

  @Test
  public void countsNoSettingsDrop() {
    when(repository.findByRecipientId(anyString())).thenReturn(List.of());

    webhook.handleWebhook("recipient-1", payload("new_donation")).join();

    verify(rabbit, never()).sendCommand(any());
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_RECEIVED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_HANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
  }

  @Test
  public void countsUnhandledDropForUnknownEvent() {
    when(repository.findByRecipientId(anyString())).thenReturn(
      List.of(settings())
    );

    webhook.handleWebhook("recipient-1", payload("unknown_event")).join();

    verify(rabbit, never()).sendCommand(any());
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_RECEIVED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "unknown_event"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "unknown_event"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_HANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "unknown_event"
        )
        .count()
    );
  }

  @Test
  public void countsInvalidOnParseFailure() throws Exception {
    when(repository.findByRecipientId(anyString())).thenReturn(
      List.of(settings())
    );
    when(
      mapper.readValueFromTree(
        any(JsonNode.class),
        eq(TributeDonationPayload.class)
      )
    ).thenThrow(new IOException("malformed payload"));

    assertThrows(RuntimeException.class, () ->
      webhook.handleWebhook("recipient-1", payload("new_donation"))
    );

    verify(rabbit, never()).sendCommand(any());
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_INVALID_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      0,
      registry
        .counter(
          TributeMetrics.EVENTS_HANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
  }

  private static TributePayload payload(String name) {
    return new TributePayload(
      name,
      Instant.now(),
      null,
      JsonNode.createObjectNode(Map.of())
    );
  }

  private static TributeDonationPayload donationPayload() {
    return new TributeDonationPayload(
      42,
      "donation-name",
      "Hello!",
      "month",
      1000,
      "RUB",
      false,
      "https://example.com",
      "email@example.com",
      "trb-1",
      12345,
      "stCarolas"
    );
  }

  private static RecipientSettings settings() {
    return new RecipientSettings(
      "id",
      "recipient-1",
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true,
      true
    );
  }
}

