package io.github.opendonationassistant.tribute.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

@Singleton
public class TributeMetrics {

  public static final String EVENTS_RECEIVED_METRIC_NAME =
    "tribute.events.received";
  public static final String EVENTS_HANDLED_METRIC_NAME = "tribute.events.handled";
  public static final String EVENTS_UNHANDLED_METRIC_NAME =
    "tribute.events.unhandled";
  public static final String EVENTS_NOSETTINGS_METRIC_NAME =
    "tribute.events.nosettings";
  public static final String EVENTS_DISABLED_METRIC_NAME =
    "tribute.events.disabled";
  public static final String EVENTS_UNAUTHORIZED_METRIC_NAME =
    "tribute.events.unauthorized";
  public static final String EVENTS_INVALID_METRIC_NAME = "tribute.events.invalid";
  public static final String TYPE_TAG = "type";
  public static final String UNKNOWN = "unknown";

  private final MeterRegistry registry;

  @Inject
  public TributeMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public void eventReceived(@Nullable String type) {
    counter(EVENTS_RECEIVED_METRIC_NAME, type).increment();
  }

  public void eventHandled(@Nullable String type) {
    counter(EVENTS_HANDLED_METRIC_NAME, type).increment();
  }

  public void eventUnhandled(@Nullable String type) {
    counter(EVENTS_UNHANDLED_METRIC_NAME, type).increment();
  }

  public void eventNoSettings(@Nullable String type) {
    counter(EVENTS_NOSETTINGS_METRIC_NAME, type).increment();
  }

  public void eventDisabled(@Nullable String type) {
    counter(EVENTS_DISABLED_METRIC_NAME, type).increment();
  }

  public void eventUnauthorized(@Nullable String type) {
    counter(EVENTS_UNAUTHORIZED_METRIC_NAME, type).increment();
  }

  public void eventInvalid(@Nullable String type) {
    counter(EVENTS_INVALID_METRIC_NAME, type).increment();
  }

  private Counter counter(String name, @Nullable String type) {
    return registry.counter(
      name,
      TYPE_TAG,
      Optional.ofNullable(type).orElse(UNKNOWN)
    );
  }
}