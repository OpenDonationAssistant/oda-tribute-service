package io.github.opendonationassistant.tribute.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

public class TributeMetricsTest {

  @Test
  public void countsReceivedEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventReceived("new_donation");
    metrics.eventReceived("new_donation");
    metrics.eventReceived("new_subscription");
    metrics.eventReceived(null);

    assertEquals(
      2,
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
          TributeMetrics.EVENTS_RECEIVED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_subscription"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_RECEIVED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          TributeMetrics.UNKNOWN
        )
        .count()
    );
  }

  @Test
  public void countsHandledEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventHandled("new_donation");
    metrics.eventHandled("new_donation");
    metrics.eventHandled("new_digital_product");

    assertEquals(
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_HANDLED_METRIC_NAME,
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
          "new_digital_product"
        )
        .count()
    );
  }

  @Test
  public void countsUnhandledEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventUnhandled("unknown_type");
    metrics.eventUnhandled("unknown_type");
    metrics.eventUnhandled(null);

    assertEquals(
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "unknown_type"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_UNHANDLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          TributeMetrics.UNKNOWN
        )
        .count()
    );
  }

  @Test
  public void countsNoSettingsEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventNoSettings("new_donation");
    metrics.eventNoSettings("new_donation");
    metrics.eventNoSettings("new_subscription");

    assertEquals(
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_NOSETTINGS_METRIC_NAME,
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
          "new_subscription"
        )
        .count()
    );
  }

  @Test
  public void countsUnauthorizedEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventUnauthorized("unknown");
    metrics.eventUnauthorized("unknown");

    assertEquals(
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_UNAUTHORIZED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "unknown"
        )
        .count()
    );
  }

  @Test
  public void countsDisabledEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventDisabled("new_donation");
    metrics.eventDisabled("new_donation");
    metrics.eventDisabled("new_subscription");

    assertEquals(
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_DISABLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_donation"
        )
        .count()
    );
    assertEquals(
      1,
      registry
        .counter(
          TributeMetrics.EVENTS_DISABLED_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          "new_subscription"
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
  public void countsInvalidEventsPerType() {
    var registry = new SimpleMeterRegistry();
    var metrics = new TributeMetrics(registry);

    metrics.eventInvalid("new_donation");
    metrics.eventInvalid(null);
    metrics.eventInvalid(null);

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
      2,
      registry
        .counter(
          TributeMetrics.EVENTS_INVALID_METRIC_NAME,
          TributeMetrics.TYPE_TAG,
          TributeMetrics.UNKNOWN
        )
        .count()
    );
  }
}