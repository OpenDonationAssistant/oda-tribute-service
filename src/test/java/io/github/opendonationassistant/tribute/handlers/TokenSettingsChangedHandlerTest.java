package io.github.opendonationassistant.tribute.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.opendonationassistant.tribute.RecipientSettings;
import io.github.opendonationassistant.tribute.RecipientSettingsRepository;
import io.github.opendonationassistant.tribute.handlers.TokenSettingsChangedHandler.TokenSettingsChanged;
import io.micronaut.serde.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class TokenSettingsChangedHandlerTest {

  private final RecipientSettingsRepository repository = mock(
    RecipientSettingsRepository.class
  );
  private final TokenSettingsChangedHandler handler =
    new TokenSettingsChangedHandler(mock(ObjectMapper.class), repository);

  @Test
  public void ignoresTokenSettingsOfAnotherSystem() throws Exception {
    handler.handle(event("Twitch", true, false, settings()));

    verifyNoInteractions(repository);
  }

  @Test
  public void insertsSettingsOfATributeToken() throws Exception {
    when(repository.findByTokenId("token-1")).thenReturn(Optional.empty());
    when(
      repository.findByRecipientIdOrderByIdDesc("recipient-1")
    ).thenReturn(List.of());

    handler.handle(event("Tribute", true, false, settings()));

    var saved = capture("save");
    assertNotNull(saved.id());
    assertEquals(expected(saved.id(), "token-1", true, false), saved);
    verify(repository, never()).update(any());
  }

  @Test
  public void updatesTheRowFoundByTokenId() throws Exception {
    when(repository.findByTokenId("token-1")).thenReturn(
      Optional.of(existing("existing-id", "token-1"))
    );

    handler.handle(event("Tribute", true, false, settings()));

    var updated = capture("update");
    assertEquals("existing-id", updated.id());
    assertEquals("token-1", updated.tokenId());
    verify(repository, never()).save(any());
    verify(repository, never()).findByRecipientIdOrderByIdDesc(anyString());
  }

  @Test
  public void doesNotOverwriteAnotherTributeTokenOfTheSameRecipient()
    throws Exception {
    when(repository.findByTokenId("token-2")).thenReturn(Optional.empty());
    when(
      repository.findByRecipientIdOrderByIdDesc("recipient-1")
    ).thenReturn(List.of(existing("other-token-row", "token-1")));

    handler.handle(event("token-2", "Tribute", true, false, settings()));

    var saved = capture("save");
    assertEquals("token-2", saved.tokenId());
    assertEquals("recipient-1", saved.recipientId());
    verify(repository, never()).update(any());
  }

  @Test
  public void deletedTokenIsStoredAsDisabled() throws Exception {
    when(repository.findByTokenId("token-1")).thenReturn(Optional.empty());
    when(
      repository.findByRecipientIdOrderByIdDesc("recipient-1")
    ).thenReturn(List.of());

    handler.handle(event("Tribute", true, true, settings()));

    var saved = capture("save");
    assertTrue(saved.deleted());
    assertFalse(saved.enabled());
  }

  @Test
  public void missingSettingKeysAreStoredAsFalse() throws Exception {
    when(repository.findByTokenId("token-1")).thenReturn(Optional.empty());
    when(
      repository.findByRecipientIdOrderByIdDesc("recipient-1")
    ).thenReturn(List.of());

    handler.handle(event("Tribute", true, false, Map.of()));

    var saved = capture("save");
    assertFalse(saved.handleDonations());
    assertFalse(saved.handleSubscriptions());
    assertFalse(saved.handlePurchases());
    assertFalse(saved.triggerAlerts());
    assertFalse(saved.triggerDonaton());
    assertFalse(saved.triggerReel());
    assertFalse(saved.addToGoal());
    assertFalse(saved.countInTop());
    assertFalse(saved.subscriptionsTriggerAlerts());
    assertFalse(saved.subscriptionsTriggerDonaton());
    assertFalse(saved.subscriptionsTriggerReel());
    assertFalse(saved.subscriptionsAddToGoal());
    assertFalse(saved.subscriptionsCountInTop());
    assertFalse(saved.purchasesTriggerAlerts());
    assertFalse(saved.purchasesTriggerDonaton());
    assertFalse(saved.purchasesTriggerReel());
    assertFalse(saved.purchasesAddToGoal());
    assertFalse(saved.purchasesCountInTop());
  }

  private RecipientSettings capture(String method) {
    var captor = ArgumentCaptor.forClass(RecipientSettings.class);
    if ("save".equals(method)) {
      verify(repository).save(captor.capture());
    } else {
      verify(repository).update(captor.capture());
    }
    return captor.getValue();
  }

  private static TokenSettingsChanged event(
    String system,
    boolean enabled,
    boolean deleted,
    Map<String, Object> settings
  ) {
    return event("token-1", system, enabled, deleted, settings);
  }

  private static TokenSettingsChanged event(
    String tokenId,
    String system,
    boolean enabled,
    boolean deleted,
    Map<String, Object> settings
  ) {
    return new TokenSettingsChanged(
      tokenId,
      "tribute",
      "recipient-1",
      system,
      enabled,
      deleted,
      settings
    );
  }

  private static Map<String, Object> settings() {
    return Map.ofEntries(
      Map.entry("handleDonations", true),
      Map.entry("handleSubscriptions", false),
      Map.entry("handlePurchases", true),
      Map.entry("triggerAlerts", true),
      Map.entry("triggerDonaton", false),
      Map.entry("triggerReel", true),
      Map.entry("addToGoal", false),
      Map.entry("countInTop", true),
      Map.entry("subscriptionsTriggerAlerts", false),
      Map.entry("subscriptionsTriggerDonaton", true),
      Map.entry("subscriptionsTriggerReel", false),
      Map.entry("subscriptionsAddToGoal", true),
      Map.entry("subscriptionsCountInTop", false),
      Map.entry("purchasesTriggerAlerts", true),
      Map.entry("purchasesTriggerDonaton", false),
      Map.entry("purchasesTriggerReel", true),
      Map.entry("purchasesAddToGoal", false),
      Map.entry("purchasesCountInTop", true)
    );
  }

  /** The alternating flags make a swapped mapping visible. */
  private static RecipientSettings expected(
    String id,
    String tokenId,
    boolean enabled,
    boolean deleted
  ) {
    return new RecipientSettings(
      id,
      "recipient-1",
      tokenId,
      enabled,
      deleted,
      true, // handleDonations
      false, // handleSubscriptions
      true, // handlePurchases
      true, // triggerAlerts
      false, // triggerDonaton
      true, // triggerReel
      false, // addToGoal
      true, // countInTop
      false, // subscriptionsTriggerAlerts
      true, // subscriptionsTriggerDonaton
      false, // subscriptionsTriggerReel
      true, // subscriptionsAddToGoal
      false, // subscriptionsCountInTop
      true, // purchasesTriggerAlerts
      false, // purchasesTriggerDonaton
      true, // purchasesTriggerReel
      false, // purchasesAddToGoal
      true // purchasesCountInTop
    );
  }

  private static RecipientSettings existing(String id, String tokenId) {
    return expected(id, tokenId, true, false);
  }
}
