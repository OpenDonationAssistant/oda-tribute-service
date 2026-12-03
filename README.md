# ODA Tribute Service
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/OpenDonationAssistant/oda-tribute-service)
![Sonar Tech Debt](https://img.shields.io/sonar/tech_debt/OpenDonationAssistant_oda-tribute-service?server=https%3A%2F%2Fsonarcloud.io)
![Sonar Violations](https://img.shields.io/sonar/violations/OpenDonationAssistant_oda-tribute-service?server=https%3A%2F%2Fsonarcloud.io)
![Sonar Tests](https://img.shields.io/sonar/tests/OpenDonationAssistant_oda-tribute-service?server=https%3A%2F%2Fsonarcloud.io)
![Sonar Coverage](https://img.shields.io/sonar/coverage/OpenDonationAssistant_oda-tribute-service?server=https%3A%2F%2Fsonarcloud.io)

## Running Locally with Docker

Pre-built Docker images are published to the GitHub Container Registry on every push to `main`.

### Prerequisites

- [Docker](https://docs.docker.com/get-docker/)
- A running **PostgreSQL** instance
- A running **RabbitMQ** instance
- A **JWKS URI** from a Keycloak (or compatible OIDC) instance

### Quick Start

```bash
docker run --rm -p 8080:8080 \
  -e JWKS_URI="https://your-keycloak.example.com/realms/your-realm/protocol/openid-connect/certs" \
  -e JDBC_URL="jdbc:postgresql://host.docker.internal:5432/postgres" \
  -e JDBC_USER="postgres" \
  -e JDBC_PASSWORD="postgres" \
  -e RABBITMQ_HOST="host.docker.internal" \
  ghcr.io/opendonationassistant/oda-tribute-service:latest
```

The service will be available at `http://localhost:8080`.

### Available Image Tags

| Tag | Description |
|-----|-------------|
| `latest` | Most recent build from `main` branch |
| `<number>` | Specific build version (e.g., `42`) |

All images are available at `ghcr.io/opendonationassistant/oda-tribute-service`.

### Configuration

The service is configured via environment variables:

| Variable | Default | Description |
|----------|---------|-------------|
| `JWKS_URI` | _(required)_ | JWKS endpoint URL for JWT signature verification |
| `JDBC_URL` | `jdbc:postgresql://localhost/postgres` | PostgreSQL JDBC connection URL |
| `JDBC_USER` | `postgres` | PostgreSQL username |
| `JDBC_PASSWORD` | `postgres` | PostgreSQL password |
| `RABBITMQ_HOST` | `localhost` | RabbitMQ hostname |

### Docker Compose Example

For a full local environment with PostgreSQL and RabbitMQ:

```yaml
version: "3.8"
services:
  postgres:
    image: postgres:16
    environment:
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: postgres
      POSTGRES_DB: postgres
    ports:
      - "5432:5432"

  rabbitmq:
    image: rabbitmq:4-management
    ports:
      - "5672:5672"
      - "15672:15672"

  tribute-service:
    image: ghcr.io/opendonationassistant/oda-tribute-service:latest
    ports:
      - "8080:8080"
    environment:
      JWKS_URI: "https://your-keycloak.example.com/realms/your-realm/protocol/openid-connect/certs"
      JDBC_URL: "jdbc:postgresql://postgres:5432/postgres"
      JDBC_USER: "postgres"
      JDBC_PASSWORD: "postgres"
      RABBITMQ_HOST: "rabbitmq"
    depends_on:
      - postgres
      - rabbitmq
```

Save as `docker-compose.yml` and run:

```bash
docker compose up
```

## Webhook

Tribute calls `POST /tribute/webhook/{recipientId}` (anonymous, `application/json`) for every event of a
connected account; the path variable is the ODA recipient the Tribute token belongs to. Every delivery has to
carry a valid `trbt-signature` (see below).

| Situation | Response | Metric |
|-----------|----------|--------|
| request signature is missing or does not match the Tribute API key | `401 Unauthorized` | `tribute.events.unauthorized` |
| no token settings stored for the recipient | `204 No Content` | `tribute.events.nosettings` |
| token disabled or deleted | `204 No Content` | `tribute.events.disabled` |
| event is not a revenue event (`cancelled_donation`, `cancelled_subscription`, `physical_order_*`, `digital_product_refunded`, …) | `204 No Content` | `tribute.events.unhandled` |
| event group is switched off in the settings (`handleDonations`, `handleSubscriptions`, `handlePurchases`) | `204 No Content` | `tribute.events.disabled` |
| payload cannot be parsed, or has no id, no/blank currency or a non-positive amount | `400 Bad Request` | `tribute.events.invalid` |
| accepted and published to the `commands` exchange | `200 OK` | `tribute.events.handled` |

`tribute.events.received` is counted for every **verified** delivery. The counters that can be reached before the
signature is checked — `nosettings`, the disabled/deleted-token part of `disabled`, and `unauthorized` — are tagged
`type="unknown"` on purpose: the event name comes from the request body, and an unauthenticated caller must not be
able to grow the metric registry by inventing names. The `handle*` gate keeps the event name, because it runs after
the signature is verified. Tribute retries anything that is not `2xx`, so events that can never be handled are
acknowledged with `204`, while a malformed payload is answered with `400` and logged at `WARN` — including the
offending payload — for an operator to inspect.

Handled events are `new_donation`, `recurrent_donation`, `new_subscription`, `renewed_subscription` and
`new_digital_product`. Every one of them becomes an `AddHistoryItemCommand` with `system = "Tribute"`,
`event = "payment"` and a globally unique `paymentId` (the history service dedupes on it across all recipients).

`event = "payment"` is the type the rest of the platform keys on: the console renders the Tribute history filter as
`system = "Tribute"` plus `event = "payment"`, `oda-automation-service`'s donation trigger, `oda-indexes-service`
and `oda-streamelements-service` ignore everything else, and an alert reaches the alert widget only for that type.
The Tribute event kind is not lost — it is encoded in the `paymentId`, which the history service exposes as the
item's `originId` (`donation`, `recurrent`, `subscription`, `purchase`):

| Event | `paymentId` |
|-------|-------------|
| `new_donation` | `tribute:<recipientId>:donation:<donation_request_id>` |
| `recurrent_donation` | `tribute:<recipientId>:recurrent:<donation_request_id>-<created_at epoch second>` |
| `new_subscription`, `renewed_subscription` | `tribute:<recipientId>:subscription:<subscription_id>-<period_id>` |
| `new_digital_product` | `tribute:<recipientId>:purchase:<purchase_id>` |

Amounts come from `amount` for donations and digital products, and from `price` for subscriptions — that is
the gross amount paid, while `amount` there is net of the commission. Tribute reports the smallest currency
unit, so `1500` with currency `rub` becomes `15.00 RUB`.

## Token settings

Settings are taken from the `Tribute` token of recipient-service: the service consumes
`event.TokenSettingsChanged` from the `recipient` exchange (queue `tribute.events`), ignores events of every
other system, and stores one row per Tribute token in `recipient_settings`. A row is keyed by the token id
(a row written before token ids were stored is adopted once, so legacy settings are not duplicated) and keeps
the token state (`enabled`, `deleted`) next to the flags. When a recipient owns several Tribute tokens — the
console mints a new token id every time the integration is added again — the webhook uses the newest row that
is still enabled, so deleting an old token never switches the active one off.

| Setting | Effect |
|---------|--------|
| `handleDonations` | handle `new_donation` and `recurrent_donation` |
| `handleSubscriptions` | handle `new_subscription` and `renewed_subscription` |
| `handlePurchases` | handle `new_digital_product` |
| `triggerAlerts`, `triggerReel`, `triggerDonaton`, `addToGoal`, `countInTop` | `triggerAlert`, `triggerReel`, `triggerDonaton`, `addToGoal`, `addToTop` of a donation |
| `subscriptionsTriggerAlerts`, `subscriptionsTriggerReel`, `subscriptionsTriggerDonaton`, `subscriptionsAddToGoal`, `subscriptionsCountInTop` | the same flags of a subscription |
| `purchasesTriggerAlerts`, `purchasesTriggerReel`, `purchasesTriggerDonaton`, `purchasesAddToGoal`, `purchasesCountInTop` | the same flags of a digital product |

A missing setting counts as `false`. A token that is switched off keeps its row (`enabled = false`), a deleted
token keeps it with `enabled = false, deleted = true`, so its webhooks are still acknowledged (`204`) instead of
being retried.

### Signature verification (enforced)

`recipientId` is the public ODA username, so the path alone cannot authenticate a delivery: without a signature
anyone could forge a donation into the overlay, goals, tops and automation. Tribute signs every request with
`trbt-signature` — HMAC-SHA256 over the raw request body, keyed with the streamer's Tribute API key. That key is
exactly the value recipient-service stores as the `Tribute` token, so the service resolves it over the shared RPC
(`TokenRPC.TokenRequest(recipientId, refreshTokenId)`, where the second argument is this service's `token_id`)
instead of keeping a copy of the secret in its own database.

The check runs before any event is processed and fails closed: a missing header (`MISSING_SIGNATURE`), a settings
row without a token id (`MISSING_TOKEN_ID`), an unresolvable token or RPC failure/timeout (`TOKEN_UNAVAILABLE`), or
a digest that does not match (`MISMATCH`) all answer `401` and increment `tribute.events.unauthorized`. Tribute
retries non-2xx deliveries for about 24 hours, so a transient recipient-service outage delays a donation instead
of losing it. The header is accepted in the hex (upper- or lower-case) and base64 encodings of the same digest,
because Tribute documents the algorithm but not an encoding; every candidate is derived from the same secret.

Operational notes:

- The API key is cached for 30 s per token id (only successful lookups are cached), so a burst of deliveries costs
  one RPC instead of one per request, and a rotated key costs at most that window of `401`s — which Tribute
  retries. The RPC itself is bounded twice: `rabbitmq.rpc.timeout: 3s` makes the client abandon the call and a 3 s
  ceiling in the verifier keeps one unresponsive recipient-service from pinning a webhook thread.
- A settings row without a token id cannot be verified and therefore answers `401`. Rows of the current schema
  always carry one (`token_id` is `not null`); only a database created by an older schema could hold such a row, and
  re-saving the Tribute integration once fixes it by emitting `TokenSettingsChanged`.
- `tribute.events.unauthorized` rising without a matching traffic change means the stored API key no longer
  matches the Tribute dashboard (regenerated key) or a delivery comes from someone else.
