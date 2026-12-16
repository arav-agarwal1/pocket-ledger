# Pocket Ledger — Technical Specification (v1.2)

The technical contract for the app and the API: schema, endpoints, protocols, algorithms and build phases. Code comments cite it by section (`§6`, `§4.4`, invariant numbers and so on). For a shorter overview start with [`ARCHITECTURE.md`](ARCHITECTURE.md).

- **Package** `dev.pocketledger.app`
- **App** Android native, Kotlin + Jetpack Compose, minSdk 24, targetSdk 35
- **Backend** FastAPI (Python 3.11+), MySQL 8.0, `uv` + `ruff` + `pytest`
- **Local DB** SQLite via Room
- **Auth** opaque bearer device token; phone + OTP (MSG91) as an optional second credential
- **Dev DB rule** never connect local dev to a real dev/prod database. Docker MySQL 8 locally.

> **v1.2 — phase frozen 23 Jul 2026.** Adds §4.1-4.3 (device fingerprint composition, account creation, probe match evaluation with confidence scoring), push op ordering and `missing_parent` handling, referential validation on entries, photo retrieval endpoints, photo upload through the durable outbox, and invariant 12.
>
> **v1.1** closed fifteen gaps left open in v1.0: OTP parameters, statement PDF generation, WhatsApp intents, export format, error envelope, rate limits, the event catalogue, the full sync op list, number and date formatting, the nudge engine, environments, account deletion mechanics, referral code generation, search behaviour, and shop-level summary computation.

---

## 1. Invariants

Load-bearing. Violating any one breaks the product.

1. **Local SQLite is the source of truth for the UI.** The app never blocks on network.
2. **One active device token per account.** Restoring on a device rotates the token and deactivates the previous device.
3. **Nothing is ever hard-deleted** — not entries, not customers, not shops, not photos, not attribution, not accounts. There is no exception.
4. **Client generates all primary UUIDs.** Server dedupes on them. Retries must never duplicate.
5. **Advertising identifiers never join ledger tables.** Separate table, separate lifecycle.
6. **Zero Android runtime permissions in v1.** Any feature needing one uses a system picker or is deferred.
7. **`/config` failure fails open.** Never lock a merchant out of his own ledger.
8. **`created_at` is server-assigned and immutable. `entry_date` is client-declared and editable.**
9. **English is the default language.** `values/` is English; `values-hi/` and future locales are opt-in. No auto-switching on device locale. Persist the choice locally and to `account.locale`.
10. **Money is integer paise end to end.** No floats, no decimals in transit, no string concatenation to build amounts.
11. **No user-visible string in Kotlin.** If it is not in `strings.xml`, it does not ship.
12. **Every ledger row is owned by an `account_id` and lives on the server.** Local SQLite is a mirror for speed and offline use, never the only copy. Shops, customers, entries — including `superseded` and `deleted` rows — plus photos and account profile all sync. The only local-only tables are `outbox`, `sync_state`, `nudge_state` and `app_state`, which are device mechanics and are correctly lost on a device change. If a merchant's phone is destroyed and he signs in on a new one, everything except those four comes back.

---

## 2. Schema (MySQL 8.0)

```sql
CREATE TABLE account (
  id                  CHAR(36)     NOT NULL PRIMARY KEY,
  referral_code       CHAR(6)      NOT NULL UNIQUE,
  referred_by         CHAR(6)      NULL,
  phone_e164          VARCHAR(16)  NULL UNIQUE,
  phone_verified_at   DATETIME     NULL,
  owner_name          VARCHAR(120) NULL,
  locale              VARCHAR(8)   NOT NULL DEFAULT 'en',
  status              ENUM('active','pending_delete','deactivated','deleted') NOT NULL DEFAULT 'active',
                      -- 'deactivated' is set by an operator after reviewing a closure
                      -- request (§15). No code path writes it. 'deleted' is retained and is
                      -- unreachable — nothing is ever hard-deleted (invariant 3).
  delete_requested_at DATETIME     NULL,
  created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  INDEX idx_phone (phone_e164),
  INDEX idx_referral (referral_code)
) ENGINE=InnoDB;

CREATE TABLE account_closure_request (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  account_id  CHAR(36)     NOT NULL,
  reason_code ENUM('not_using','using_another_app','business_closed','privacy_concern','other') NOT NULL,
  reason_note VARCHAR(500) NULL,
  status      ENUM('open','actioned') NOT NULL DEFAULT 'open',
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  actioned_at DATETIME     NULL,
  FOREIGN KEY (account_id) REFERENCES account(id),
  INDEX idx_account (account_id)
) ENGINE=InnoDB;
-- A table rather than columns on `account`: a merchant may ask more than once, and nothing is
-- ever deleted, so the history has to hold more than one row (§15).

CREATE TABLE device (
  id                 CHAR(36)     NOT NULL PRIMARY KEY,
  account_id         CHAR(36)     NOT NULL,
  token_hash         CHAR(64)     NOT NULL UNIQUE,
  is_active          TINYINT(1)   NOT NULL DEFAULT 1,
  ssaid              VARCHAR(32)  NULL,
  build_fp           VARCHAR(255) NULL,
  model              VARCHAR(80)  NULL,
  manufacturer       VARCHAR(80)  NULL,
  os_version         VARCHAR(16)  NULL,
  app_version        VARCHAR(16)  NULL,
  integrity_verdict  VARCHAR(40)  NULL,
  first_install_at   DATETIME     NULL,
  last_seen_at       DATETIME     NULL,
  created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deactivated_at     DATETIME     NULL,
  deactivated_reason ENUM('rotated','revoked','user_signout','account_deleted') NULL,
  FOREIGN KEY (account_id) REFERENCES account(id),
  INDEX idx_ssaid_active (ssaid, is_active),
  INDEX idx_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE shop (
  id         CHAR(36)     NOT NULL PRIMARY KEY,
  account_id CHAR(36)     NOT NULL,
  name       VARCHAR(120) NOT NULL,
  city       VARCHAR(80)  NULL,
  status     ENUM('active','deleted') NOT NULL DEFAULT 'active',
  version    BIGINT       NOT NULL DEFAULT 0,
  created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  FOREIGN KEY (account_id) REFERENCES account(id),
  INDEX idx_account (account_id, status)
) ENGINE=InnoDB;

CREATE TABLE customer (
  id         CHAR(36)     NOT NULL PRIMARY KEY,
  shop_id    CHAR(36)     NOT NULL,
  name       VARCHAR(120) NOT NULL,
  phone_e164 VARCHAR(16)  NULL,
  status     ENUM('active','deleted') NOT NULL DEFAULT 'active',
  version    BIGINT       NOT NULL DEFAULT 0,
  created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  FOREIGN KEY (shop_id) REFERENCES shop(id),
  INDEX idx_shop (shop_id, status)
) ENGINE=InnoDB;

CREATE TABLE entry (
  id                CHAR(36)     NOT NULL PRIMARY KEY,
  customer_id       CHAR(36)     NOT NULL,
  shop_id           CHAR(36)     NOT NULL,
  direction         ENUM('given','received') NOT NULL,
  amount_paise      BIGINT       NOT NULL,
  entry_date        DATE         NOT NULL,
  note              VARCHAR(160) NULL,
  note_source       ENUM('typed','voice') NULL,
  kind              ENUM('normal','opening_balance') NOT NULL DEFAULT 'normal',
  status            ENUM('active','superseded','deleted') NOT NULL DEFAULT 'active',
  supersedes_id     CHAR(36)     NULL,
  version           BIGINT       NOT NULL DEFAULT 0,
  client_created_at DATETIME     NOT NULL,
  created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  FOREIGN KEY (customer_id) REFERENCES customer(id),
  FOREIGN KEY (shop_id)     REFERENCES shop(id),
  INDEX idx_customer (customer_id, status),
  INDEX idx_shop_date (shop_id, entry_date),
  INDEX idx_shop_version (shop_id, version)
) ENGINE=InnoDB;

CREATE TABLE photo (
  id           CHAR(36)     NOT NULL PRIMARY KEY,
  account_id   CHAR(36)     NOT NULL,
  shop_id      CHAR(36)     NULL,
  slot         ENUM('owner','nameboard','inside','inventory') NOT NULL,
  storage_kind ENUM('inline','s3') NOT NULL DEFAULT 'inline',
  content_type VARCHAR(32)  NOT NULL DEFAULT 'image/jpeg',
  bytes        MEDIUMBLOB   NULL,
  s3_key       VARCHAR(255) NULL,
  byte_size    INT          NOT NULL,
  status       ENUM('active','deleted') NOT NULL DEFAULT 'active',
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (account_id) REFERENCES account(id),
  INDEX idx_account_slot (account_id, slot, status)
) ENGINE=InnoDB;

CREATE TABLE app_event (
  id          BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  account_id  CHAR(36)    NULL,
  shop_id     CHAR(36)    NULL,
  name        VARCHAR(64) NOT NULL,
  props       JSON        NULL,
  app_version VARCHAR(16) NULL,
  client_ts   DATETIME    NOT NULL,
  server_ts   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_name_ts (name, server_ts),
  INDEX idx_account (account_id)
) ENGINE=InnoDB;

-- deliberately isolated: never joined to ledger data
CREATE TABLE attribution (
  id                BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  account_id        CHAR(36)    NOT NULL,
  gaid              VARCHAR(64) NULL,
  install_referrer  TEXT        NULL,
  referrer_click_ts DATETIME    NULL,
  install_begin_ts  DATETIME    NULL,
  ip_coarse         VARCHAR(64) NULL,
  created_at        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE otp_challenge (
  id          CHAR(36)    NOT NULL PRIMARY KEY,
  phone_e164  VARCHAR(16) NOT NULL,
  code_hash   CHAR(64)    NOT NULL,
  purpose     ENUM('signin','change_number_old','change_number_new') NOT NULL,
  attempts    TINYINT     NOT NULL DEFAULT 0,
  consumed_at DATETIME    NULL,
  expires_at  DATETIME    NOT NULL,
  created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_phone (phone_e164, created_at)
) ENGINE=InnoDB;
```

### Local SQLite (Room)

Mirror the server tables, plus:

```sql
CREATE TABLE outbox (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  op            TEXT NOT NULL,
  payload_json  TEXT NOT NULL,
  attempts      INTEGER NOT NULL DEFAULT 0,
  next_retry_at INTEGER NOT NULL DEFAULT 0,
  created_at    INTEGER NOT NULL
);
CREATE TABLE sync_state  (shop_id TEXT PRIMARY KEY, last_version INTEGER NOT NULL DEFAULT 0);
CREATE TABLE nudge_state (key TEXT PRIMARY KEY, last_shown_at INTEGER, shown_count INTEGER NOT NULL DEFAULT 0);
CREATE TABLE app_state   (key TEXT PRIMARY KEY, value TEXT);
```

`app_state` holds `locale`, `active_shop_id`, `onboarding_complete`, `clock_warning_shown_at`, `owning_account_id`, `referred_count`, `analytics_enabled`, `feature_flags`, `remote_settings`, `customer_sort`, `tips_completed`.

`customer_sort` is §7.7's chosen ordering, and `tips_completed` is the flag §12a's coach marks are shown once against. Both are device mechanics under invariant 12 and are correctly lost on a device change — a merchant on a new phone gets the default ordering back and does not see the tips again, because his khata arrives already full.

`analytics_enabled` is §10's device-local consent gate and defaults to enabled. The Settings toggle writes it without syncing it. Turning it off atomically clears the local `app_event` queue; both event insertion and upload serialize against that change and refuse work while it is false. Turning it back on starts collection from that moment and backfills nothing.

`referred_count` is §11's figure as `session/validate` last reported it, kept here rather than on the mirrored `account` row because neither side of §2 has a column for it — it is derived server-side, and a local column would be a Room migration for a number refetched on every cold start.

`owning_account_id` is the account the mirror belongs to. It is written at `bootstrap/create` and at every `session/claim`, and when a claim or create returns an `account_id` that differs from it, the mirrored tables plus `outbox` and `sync_state` are cleared before the new identity's data is pulled — Keeping them would render one merchant's ledger inside another's khata.

---

## 3. API

Base `/v1`. Authenticated endpoints take `Authorization: Bearer <device_token>`. Tokens are 32 random bytes, base64url. The server stores only `sha256(token)` and never the token itself.

### 3.1 Error envelope

Every non-2xx returns this shape. The app maps `code` to a string resource — **never display `message` to a merchant**, it is for logs only.

```json
{ "error": { "code": "token_rotated", "message": "device superseded", "retry_after": 600 } }
```

| HTTP | code | App behaviour |
|---|---|---|
| 400 | `validation_failed` | Field-level error from `strings.xml` |
| 401 | `token_invalid` | Clear stores, go to bootstrap |
| 401 | `token_rotated` | `restore_active_elsewhere_*` screen |
| 401 | `token_revoked` | Clear stores, go to bootstrap |
| 401 | `account_deleted` | Clear stores, go to bootstrap |
| 404 | `not_found` | `error_generic` |
| 404 | `phone_not_found` | `error_phone_not_found` |
| 409 | `phone_in_use` | `error_phone_in_use` |
| 409 | `sync_conflict` | Full re-pull for that shop |
| 413 | `photo_too_large` | `photo_too_large` |
| 429 | `rate_limited` | Backoff using `retry_after` |
| 429 | `rotation_flap` | `restore_too_many_*` screen |
| 5xx | `server_error` | `error_server`, retry with backoff |

### 3.2 Rate limits

Keyed by IP and, where available, `account_id`.

| Endpoint | Limit |
|---|---|
| `POST /otp/send` | 3 per phone per 15 min; 10 per IP per hour |
| `POST /otp/verify` | 5 attempts per challenge, then the challenge is dead |
| `POST /bootstrap/create` | 5 per IP per hour |
| `POST /session/claim` | 3 per account per hour, then `rotation_flap` |
| `POST /sync/push` | 60 per minute per account |
| `POST /events` | 30 per minute per account |
| `POST /photos` | 20 per account per hour |
| `POST /account/closure-request` | 5 per account per hour |

### 3.3 Unauthenticated

```
POST /v1/bootstrap/probe
  body { ssaid, build_fp, model, manufacturer, os_version, app_version,
         first_install_at, integrity_token?, install_referrer? }
  200  { match_found, masked: { customer_count, last_used_date, shop_name_masked }|null,
         requires_otp, phone_masked }

POST /v1/bootstrap/create
  body { ...device fields, referred_by?, locale, gaid?, install_referrer?,
         account_id?, shop_id?, device_token? }
  201  { account_id, device_token, referral_code, shop: { id, name } }

POST /v1/otp/send    { phone_e164, purpose }          -> 200 { challenge_id, expires_at, resend_after }
POST /v1/otp/verify  { challenge_id, code, device{}, choice? }
                                                      -> 200 { device_token?, account_id?, mode, conflict? }
                                                      # bearer optional: §5, and see below
GET  /v1/config?app_version=                          -> 200 { min_supported_version, latest_version,
                                                               server_time, feature_flags{}, settings{} }
```

`settings` is §12a's string→string map and is additive: an old app ignores keys it does not know, which is §3's permanent long tail costing nothing.

### 3.4 Authenticated

```
POST   /v1/session/validate  { device{}? } -> { account, shops[], device_token? }   # token: §4.5
                                           # account.referred_count: §11
POST   /v1/session/claim     { device{} }  -> { device_token, account_id }          # bearer optional
POST   /v1/session/signout                 -> 204                  # documented, NOT implemented in v1

POST   /v1/sync/push  { ops[] }        -> { accepted[], rejected[{uuid,reason}], shop_versions{},
                                            clock_skew }                       # clock_skew: §7.5
GET    /v1/sync/pull?shop_id=&since_version=&limit=
                                       -> { shop, customers[], entries[], version, has_more }

# Shop create/edit is `upsert_shop` through POST /v1/sync/push.
# There are no dedicated /v1/shops mutation routes in v1.
PATCH  /v1/account          { owner_name?, locale? }   # documented, NOT implemented in v1
POST   /v1/account/phone/change  { new_phone }
POST   /v1/account/closure-request  { reason_code, reason_note? }  -> 204            # §15
DELETE /v1/account                                     # retained for old clients, §15
GET    /v1/account/export                              # documented, NOT implemented in v1
GET    /v1/photos                      -> { photos: [{ id, slot, shop_id, byte_size, created_at }] }
GET    /v1/photos/{id}                 -> image bytes, or { data_b64, content_type }
POST   /v1/photos           { id, slot, shop_id?, data_b64, content_type }   # <- upload_photo
DELETE /v1/photos/{id}                                                      # <- delete_photo
POST   /v1/events           { events[] }
```

**`session/claim` is the one endpoint here whose bearer is optional.** With a bearer it authenticates normally, including a token already deactivated as `rotated` — that is §4.4's ACTIVE_ELSEWHERE reclaim, and the only place a deactivated token is a valid credential. Without one it falls back to §4.3's SSAID match, which is how §4.4's RESTORE_PROMPT branch reaches it holding no token at all. **An SSAID-only claim is permitted only where `account.phone_verified_at IS NULL`** — otherwise `401 token_invalid`, and the merchant goes down the OTP path (I8).

**`session/validate` takes an optional `{ device{} }` body** and returns `device_token` only when presenting it caused a rotation — §4.5. A client that sends no body behaves exactly as it did before, which is what keeps old app versions working.

**`otp/verify` is the second endpoint whose bearer is optional**, and it is listed above under *Unauthenticated* only because that is where §3.3 first put it. With a bearer the current account is known and all three of §5's branches are reachable; without one there is no current account, so the only reachable outcome is `mode='restored'` — which is §4.4's SIGN_IN_TO_RESTORE, entered from NO_TOKEN holding nothing. **An unknown phone with no bearer is `404 not_found`**: §4.2 makes `bootstrap/create` the only path that mints an account, so restore is the only thing that call can mean. `local_account_has_data` is derived server-side by counting the bearer account's customers and entries, and is never accepted from the client.

**`/account/phone/change` proves both halves off `otp_challenge`**, and needs no schema addition: it succeeds only where a consumed `change_number_old` challenge exists for the account's current number *and* a consumed `change_number_new` challenge exists for `new_phone`, both inside a bounded recent window. Nothing holds a pending number between the two verifications.

**Sync op names** — complete, no others exist in v1:

```
upsert_shop · upsert_customer · upsert_entry · delete_customer
delete_entry · supersede_entry · upsert_account_profile
upload_photo · delete_photo
```

Every op payload carries the entity `id` (client-generated UUID) and a `client_ts`. The server is idempotent on `id` for `upsert_*` and on `(id, status)` for `delete_*`.

**`upsert_shop` is the only v1 shop mutation transport.** Shop setup, a second-shop create and
name/city edits all commit the local row and outbox op together, then travel through
`POST /v1/sync/push`. A new client UUID inserts the shop for the bearer account; replaying the same
content is accepted without another version bump, and changed content updates the same row and
bumps its version once. There is no `POST /v1/shops` or `PATCH /v1/shops/{id}` route. This keeps the
mutation local-first and gives shops the same ordering, retry and idempotency guarantees as their
customers and entries. `app_state.active_shop_id` is device-local selection state and does not
sync.

**Seven of the nine travel inside `/sync/push`. The two photo ops do not.** `upload_photo` dispatches to `POST /v1/photos` and `delete_photo` to `DELETE /v1/photos/{id}`; §9's *"the same durable outbox"* is about the queue and its retry discipline, not about the transport, and the outbox row holds a pointer to the staged file rather than the bytes. A 100-op batch at §9's 200 KB cap is a multi-megabyte request on a 2G connection, and §3.2 rate-limits `POST /photos` separately for exactly this reason. The consequence, which §6's ordering rule does not reach, is in §9: an upload waits for its parent.

**Three lines above are documented and deliberately not implemented in v1** — `PATCH /v1/account`, `GET /v1/account/export` and `POST /v1/session/signout`. Nothing calls any of them and nothing may. Each is declined for a reason that still holds: the profile is written through the outbox so a settings edit survives being made offline; the export bundle is generated on the device, as §8.1's statement PDF already is; and sign-out has no row in P15 and no defined way back to a khata recoverable only by phone.

**`upsert_account_profile` is the only write path for `account.owner_name` and `account.locale`**, and `PATCH /v1/account` is deliberately not implemented in v1. Its `id` is the `account_id`, and it is idempotent on that: an op whose values match the row writes nothing. Invariant 1 is what decides this — a settings edit must survive being made offline, and the outbox is the only machinery in the app that makes that true. A direct `PATCH` either blocks on the network or drops the edit.

---

## 4. Device fingerprinting, account creation and restore

### 4.1 What the fingerprint is

Collected on the app side at `bootstrap/probe`, `bootstrap/create`, `session/claim`, and on `session/validate` at most once per rolling 24 hours. Written to the `device` row at the latter three, all of which are authenticated or minting; `/sync/push` carries ledger ops and is not a fingerprint transport. On an existing active row, validate evaluates §4.5's SSAID-change rotation **before any write** and never overwrites `ssaid`. A same-device refresh may update only `last_seen_at`, `build_fp`, `model`, `manufacturer`, `os_version`, `app_version` and `integrity_verdict`. A genuinely new handset gets its SSAID on the new row created after rotation.

**`bootstrap/probe` never writes to `device`.** Not a fingerprint column, not `last_seen_at`. The matched row belongs to whoever used the handset before; refreshing it at probe overwrites the divergence that produces a `weak` verdict, and stamping `last_seen_at` makes the 30-day changed-hands rule in §4.3 unreachable. The presented fingerprint is recorded in the `restore_prompt_shown` event instead.

| Field | Source | Behaviour |
|---|---|---|
| `ssaid` | `Settings.Secure.ANDROID_ID` | 64-bit hex. Scoped to (app signing key, user, device) since Android 8. Survives uninstall and reinstall. **Resets on factory reset.** Same value for a cloned app in the same Android user. |
| `build_fp` | `Build.FINGERPRINT` | Changes on OS update or ROM change |
| `model` | `Build.MODEL` | |
| `manufacturer` | `Build.MANUFACTURER` | |
| `os_version` | `Build.VERSION.RELEASE` + `SDK_INT` | |
| `app_version` | `versionName` + `versionCode` | |
| `first_install_at` | `PackageManager.getPackageInfo().firstInstallTime` | Resets on true uninstall; useful for spotting a phone that changed hands |
| `integrity_verdict` | Play Integrity Standard API; project number and server decoder credentials injected by environment | Nullable and fail-open; store the strongest known label in `STRONG → DEVICE → BASIC` order, otherwise null. Logged, never used to block in v1. Debug stores null and never fabricates a verdict. |
| `install_referrer` | Play Install Referrer | Read once, on first launch only |
| `locale`, `timezone` | Device settings | Support and rollout context |

**Caveats that must be handled, not assumed away:**

- `ssaid` can be null or an empty string on a small number of devices and on some emulators. Treat null as "no match possible" — never as a match key.
- `ssaid` differs between debug, staging and release builds, because it is keyed on the signing key. Testing restore across build types will not work; test within one build type.
- IMEI and serial are unavailable from Android 10 and must never be requested.
- No fingerprint field is an identity. They are corroborating evidence for a restore prompt, nothing more.

### 4.2 Account creation

The account and first shop exist **locally before the merchant sees the first product screen**, with no network dependency and before any input. Room creates both with client UUIDs, plus `app_state.owning_account_id` and `app_state.active_shop_id`, in one transaction. The shop starts with `name = ''`; entering a name renames that row and enqueues the ordinary `upsert_shop`.

`POST /v1/bootstrap/create` remains the only path that mints the server account. For the current client it **links the already-local identity** when connectivity is available; it is not tied to shop-name entry and does not gate onboarding or ledger use.

```
ensureLocalIdentity():
  account_id     = uuid4()                            # client-generated
  shop_id        = uuid4()                            # client-generated
  pending_token  = secure_random(32 bytes, base64url) # encrypted device storage, not Block Store yet

  ROOM TRANSACTION:
    INSERT account (id=account_id, referral_code='', locale='en', status='active')
    INSERT shop (id=shop_id, account_id, name='', status='active', version=0)
    INSERT app_state ('owning_account_id', account_id)
    INSERT app_state ('active_shop_id', shop_id)

create(deviceFields, account_id, shop_id, pending_token, referred_by?, locale, gaid?, install_referrer?):
  referral_code  = random 6 chars from the safe alphabet, retry on collision (max 5)
  device_id      = uuid4()

  INSERT account (id=account_id, referral_code, referred_by, locale, status='active')
  INSERT device  (id, account_id, token_hash=sha256(pending_token), is_active=1, <all fingerprint fields>)
  INSERT shop    (id=shop_id, account_id, name='', status='active', version=0)
  INSERT attribution (account_id, gaid, install_referrer, ...)   # separate table, never joined

  RETURN { account_id, device_token: pending_token, referral_code, shop }
```

The three supplied fields are all-present or all-absent. Omitting all three invokes the legacy server-generated flow so old `/v1` clients continue to work; a partial set is `400 validation_failed`.

The supplied triple is idempotent. If the server already holds that account id, shop id and token hash together, an identical retry returns the same account, token, referral code and shop without inserting anything. If any supplied id or token hash already belongs to a different combination, the response is `409 sync_conflict` and the transaction changes nothing. The client keeps its local account, shop, outbox and pending token unchanged; it never remaps or discards the khata on this failure.

After a successful link the client updates the local account's server-owned referral code without overwriting offline profile/shop edits, promotes the pending token into the ordinary encrypted token and Block Store, then drains the outbox. The server shop therefore starts empty and the queued rename lands before queued customers and entries.

The account and shop exist before the merchant knows an account exists — that is the whole point of the zero-signup design. They exist locally even in airplane mode, and the server receives the same identity later.

`referred_by` is set only if the Play Install Referrer string contains a valid, existing referral code. It is never editable afterwards.

### 4.3 Match evaluation at probe

`POST /v1/bootstrap/probe` decides whether to offer a restore. Never auto-restores.

```
probe(deviceFields):
  if ssaid is null or empty:  return { match_found: false }

  candidates = SELECT * FROM device
               WHERE ssaid = :ssaid AND is_active = 1
               JOIN account ON account.status = 'active'
               ORDER BY last_seen_at DESC

  if candidates is empty:     return { match_found: false }

  d = candidates[0]
  confidence = 'weak'
  if d.build_fp == :build_fp and d.model == :model:            confidence = 'strong'
  if :first_install_at > d.last_seen_at + 30 days:             confidence = 'weak'

  account = d.account
  return {
    match_found:  true,
    confidence:   confidence,
    requires_otp: account.phone_verified_at is not null,
    phone_masked: mask(account.phone_e164),
    masked: { customer_count, last_used_date, shop_name_masked }   # never names or amounts
  }
```

**How confidence is used, and only this:**

| Confidence | UI |
|---|---|
| `strong` | Restore prompt with **"Open this khata"** as the primary button |
| `weak` | Same prompt, but **"Start a new khata"** is primary and restore is secondary |

Confidence never bypasses the OTP requirement, and it never causes a silent restore. A phone that has changed hands typically presents as `weak` — same SSAID, different install timeline — which is exactly when the safer default should be in front of the new owner.

**Masking rules.** The prompt shows a customer count, a last-used date, and a shop name with all but the first word replaced by dots. Never a customer name, never an amount, never a phone number in full.

**Logging.** A probe that finds a match writes an `app_event` of `restore_prompt_shown` carrying `confidence`, `requires_otp` and the fingerprint the caller presented — see §10 for the full prop list. `app_event.account_id` is the **matched** account's id, which is the grouping key clone-farm analysis needs; it is the one event in v1 attributed to an account the caller has not authenticated as. A probe that finds no match writes nothing and touches nothing. This is the dataset that later distinguishes genuine reinstalls from clone farms — kept as history in `app_event`, never overwritten into `device`.

### 4.4 Cold start algorithm

```
onColdStart():
  token = encryptedPrefs.get("device_token")
  if token == null:
      token = blockStore.get("device_token")
      if token != null: encryptedPrefs.put(token)

  if token != null:
      r = POST /v1/session/validate { device }
      200                 -> if r.device_token: store(r.device_token)   # rotated, §4.5
                             else:              blockStore.putIfMissing(token)
                             NORMAL
      401 token_rotated   -> ACTIVE_ELSEWHERE (offer reclaim -> /session/claim)
      401 token_revoked   -> clear stores; goto NO_TOKEN
      401 account_deleted -> clear stores; goto NO_TOKEN
      429 rotation_flap   -> RESTORE_TOO_MANY (cooldown, then choose a phone)
      network error       -> OFFLINE (local data, retry with backoff)
      return

  NO_TOKEN:
    local = ensureLocalIdentity()                    # Room only; opens onboarding immediately
    p = POST /v1/bootstrap/probe
    if !p.match_found:
        c = POST /v1/bootstrap/create(local ids, pending_token)
        201 -> promote pending token; link local account; ONBOARDING; sync
        409 -> LOCAL_PENDING (keep every local row and op; do not remap)
        network/server error -> LOCAL_PENDING (usable local ledger; retry with backoff)
    else if p.requires_otp:
        SIGN_IN_TO_RESTORE(p.phone_masked)
    else:
        RESTORE_PROMPT(p.masked, p.confidence)
          "restore"     -> POST /v1/session/claim -> full pull
          "start fresh" -> POST /v1/bootstrap/create(local ids, pending_token)
                           # old account left unclaimed, never deleted
```

`LOCAL_PENDING` is not a blocking error screen. It opens the local onboarding/ledger and keeps probe/link retries underneath it. Connectivity-regained sync runs the pending probe/link before push/pull, including from WorkManager after process death. A successful link uses the same `account_id` and `shop_id`, so nothing is cleared and queued ops remain valid.

Claim and OTP restore are the only terminal calls that may return an `account_id` different from `app_state.owning_account_id`. The local mirror then belongs to a different khata and is cleared before the new one is pulled — §2. Probe failure, create failure and `sync_conflict` never clear it.

### 4.5 Token rotation and flap control
**Token rotation.** Three triggers, and no others. Each issues a new token and sets the previous device `is_active = 0, deactivated_reason = 'rotated'`:

1. `session/claim`
2. `otp/verify`
3. `session/validate` **where the presented SSAID differs from the matched `device` row's**

The third exists because a Block Store cloud restore hands a new handset the *same* token, not a rotated one — without it the old and the new phone both validate and invariant 2 is silently false. A null or empty SSAID never counts as changed, on either side: §4.1 makes it useless as a match key, and reading it as divergence would rotate every device that has one on every cold start.

**Flap detection.** Every rotation from all three triggers is recorded in one shared rolling-hour
history. Before `session/claim` or an SSAID-changing `session/validate`, more than 3 rotations in
that history returns `429 rotation_flap`. Two endpoint-specific counters would leave open the loop
the cap exists to close, where a new device rotates at validate and the old one reclaims at claim,
each taking the token back from the other forever.

A successfully verified OTP is the recovery for a capped account with a phone, so the flap
pre-check never refuses that OTP rotation. The rotation still enters the same history and therefore
counts against the next claim or SSAID-changing validate. OTP has its own send, attempt, expiry and
SIM-possession controls in §3.2 and §5. Without a phone, recovery is a 10-minute cooldown. This is
what stops a cloned app and the original ping-ponging the token without making the documented
strong-credential recovery unreachable.

---

## 5. OTP

| Parameter | Value |
|---|---|
| Code length | 6 digits, numeric |
| Expiry | 5 minutes |
| Max verify attempts | 5 per challenge |
| Resend cooldown | 30 seconds |
| Max sends | 3 per phone per 15 minutes |
| Storage | `sha256(code + challenge_id)`, never plaintext |
| Provider | MSG91, transactional route, DLT-registered template |
| Phone format | E.164, India only in v1 (`+91`, 10 digits, first digit 6-9) |

Include the SMS Retriever API hash in the template so the code auto-fills. It needs no permission.

**Sign-in collision** — `POST /v1/otp/verify` where the phone already has an account:

```
existing = account_by_phone(phone)
if existing and local_account_has_data:
    return mode='conflict', { existing_summary, local_summary }
    # client MUST present an explicit choice. Never merge silently.
    # Neither account is deleted server-side.
    # The challenge is NOT consumed and no attempt is spent — the choice
    # comes back on a second verify carrying `choice`.
elif existing:
    attach device to existing        -> mode='restored'
else:
    attach phone to current account  -> mode='attached'
    # unreachable with no bearer: there is no current account, and §4.2
    # makes bootstrap/create the only path that mints one -> 404 phone_not_found
```

Both summaries are `{ shop_name, customer_count, total_outstanding_paise, last_used_date }`. `local_account_has_data` counts the bearer account's customers and entries, server-side.

**The client renders all four summary fields**, in that order, through the four ordered placeholders on `restore_conflict_this_summary` and `restore_conflict_old_summary` — shop name, customer count (via `plural_customers`), receivable, last-used date. Nothing is composed in Kotlin. `total_outstanding_paise` is the receivable only: §7.2 forbids netting it against the payable.

**A verified number with no account behind it is `404 phone_not_found`**, not the general `not_found` — see §3.1. The app shows `error_phone_not_found` and keeps the merchant on the sign-in screen to re-enter the number. The client-side precheck against the probe's `phone_masked` shows the same string one layer earlier, before an SMS is spent.

**Resolving the collision.** The merchant's answer returns on a second `otp/verify` carrying `choice`, which is what consumes the challenge:

- `keep_this` — continue on the local account. **The number is not attached**: it belongs to the other account (§3.1's `phone_in_use` is that collision), and the spec is explicit that a number is never re-pointed at a new account. The local account stays unverified.
- `keep_old` — attach this device to the existing account, rotate the token, then apply §4.4's identity-change rule to the local mirror.

The 5-minute expiry runs while the merchant reads both summaries; an expiry there falls back to a resend rather than dead-ending.

**Change number** — OTP on the old number, then the new. Both must verify before `phone_e164` is updated. `otp/verify` on a `change_number_*` purpose consumes the challenge, issues no token and attaches nothing; `POST /v1/account/phone/change` then checks that both challenges are consumed and recent — see §3.4.

---

## 6. Sync protocol

Single active device means no conflict resolution.

**Push.** Outbox batches up to 100 ops. The server upserts by client UUID; a repeat of an applied UUID returns success without re-applying. `shop.version` is bumped on every accepted write.

**A batch carries ledger ops only.** `upload_photo` and `delete_photo` sit in the same outbox and are dispatched to the photo endpoints instead — §3.4 and §9. Everything below about ordering, `missing_parent` and repair is therefore about the seven ops that do travel here; §9 states the ordering rule photos get in its place.

**Ordering is mandatory.** Ops are sent in outbox insertion order and applied by the server in the order received, inside one transaction per batch. This matters because a merchant working offline creates a customer and then an entry against it — applying the entry first violates the foreign key. The client must never reorder or parallelise a batch.

If an op references a parent that does not exist yet, the server rejects **that op only** with `reason: 'missing_parent'` and continues with the rest of the batch. The client keeps the rejected op in the outbox and retries it on the next push, by which time the parent has usually landed.

**Repair before dropping.** On a `missing_parent` rejection the client already holds the missing parent locally, so it re-enqueues the parent `upsert_customer` **ahead of** the orphan rather than retrying the orphan alone. Only after 5 consecutive `missing_parent` rejections does it re-pull the shop in full and drop the orphan op.

**The drop is of the op, never of the row** — invariant 3 has no exception for this path, and the row stays in the merchant's khata. **The full re-pull merges: it upserts everything the server returns and never deletes a local row absent from the response**, which is exactly the state the orphan's row is in. A row that survives a drop is marked locally unsynced, so it is visible in the chip and countable on the device rather than silently divergent.

**Referential validation.** On `upsert_entry`, the server asserts `entry.shop_id == customer.shop_id` and rejects with `validation_failed` on mismatch. `entry.shop_id` is denormalised for indexing and version bumping; it must never disagree with the customer's shop.

**Pull.** `since_version` returns everything above it ordered by `version`, paged at 500. The client stores the highest version seen in `sync_state`.

**Triggers.** Every local write, app foreground, connectivity regained. Not a timer — the window between a write and an uninstall must be seconds.

If no promoted device token exists but a local account does, a trigger first runs §4.4's pending probe/link. On a no-match it idempotently links the local account and first shop, promotes the pending token, then continues the same cycle with the ordinary push and pull. A probe match stops before create and waits for the explicit restore/start-fresh choice. Network, server and `sync_conflict` failures schedule the same retry ladder and never clear or replace local rows.

**Backoff.** 2s, 8s, 30s, 2m, 10m, capped. Never surface a sync failure as a blocking dialog; the header chip is the only indicator.

**States shown:** `backup_synced` / `backup_pending` / `backup_offline`.

---

## 7. Ledger logic

### 7.1 Mutations

```
create:    INSERT status='active'
edit:      UPDATE old SET status='superseded'
           INSERT new (status='active', supersedes_id=old.id)
delete:    UPDATE SET status='deleted'      -- row retained forever
reverse:   INSERT opposite-direction row, same amount, both remain 'active'
```

The entry form has one explicit in-flight save. The first valid tap disables the save action and
dispatches one mutation; later taps are ignored until it completes. This is separate from server
UUID idempotency: without the client guard, two taps would generate two valid UUIDs and both would
correctly sync.

### 7.2 Balances

```sql
SELECT SUM(CASE WHEN direction='given' THEN amount_paise ELSE -amount_paise END)
FROM entry WHERE customer_id = ? AND status = 'active';
```

Positive means the customer owes the merchant — receivable, green. Negative is payable, red. Zero is settled: the customer stays in the list, dimmed, sorted last.

**Shop totals.** Receivable is the sum of positive customer balances; payable is the absolute sum of negative ones. Never net them into one figure.

### 7.3 Average repayment days

FIFO-match `received` entries against `given` entries for a customer, ordered by `entry_date`. For each matched paise the gap is `received.entry_date - given.entry_date`. Take the amount-weighted mean, ignore negative gaps, and require at least two settled cycles before showing a figure — below that, hide the row entirely rather than show a misleading number.

**Computed on the client, in `domain/`, over local SQLite.** Invariant 12 puts every entry row on the device, so there is no larger dataset server-side to compute over — only a second implementation of the same match, which would drift. Invariant 1 forbids the summary screen blocking on network for one of its four figures. Not denormalised in v1: no stored column on either side, derived at read time.

### 7.4 Summary periods

`today` / `this week` (Monday start) / `this month` (calendar). All on `entry_date`, never `created_at`. Fields: given, received, outstanding change, average repayment days.

### 7.5 Validation

- `entry_date` must not be in the future.
- `amount_paise > 0`.
- If `|client_ts - server_time| > 24h`, the push response sets `clock_skew: true` and the app shows `entry_clock_warning` once per 24h.
- `note` max 160 characters.
- Opening balance is `kind='opening_balance'`, `direction='given'`, at most one per customer.

### 7.6 Search

Client-side only, over local SQLite. Case-insensitive substring on `customer.name`, plus a substring match on `phone_e164` for any query made only of digits and phone punctuation (` `, `-`, `(`, `)`, `+`) carrying at least 3 digits — the last four, a full number and a prefix all match. A query containing a letter never reaches the phone column. Debounce 200 ms. No server search endpoint in v1. (Widened from a last-4-digits suffix rule on 2026-08-04.)

Active/search customer lists, removed-customer history and each customer's visible entry ledger are
Room Paging 3 sources: 40 rows per page, no placeholders, at most 120 loaded rows. Paging changes
only how rows are loaded. Settled-last/balance/name ordering, search predicates, deleted/history
visibility and active-only totals remain SQL rules, and totals are bounded aggregate queries rather
than a materialised customer list.

### 7.7 Customer ordering

P7's outstanding-first ordering is the default and is what a merchant sees until he chooses
otherwise. Four more are offered from a control on the khata screen (added 2026-08-04):

| Key | Ordering | Settled last |
|---|---|---|
| `outstanding` | `balance_paise` descending — P7, the default | yes |
| `name` | `customer.name` A–Z | no |
| `recent_activity` | last activity descending, newest first | no |
| `oldest_activity` | last activity ascending, oldest first | no |
| `newest` | `customer.created_at` descending | no |

"Last activity" is `MAX(entry_date)` over active entries, falling back to `customer.created_at` —
the same value the row already prints under the name, so the list orders by exactly the date the
merchant is reading. A row with neither sorts last under both activity orderings, ahead of nothing.
Every ordering breaks ties on `name` then `id`, so a list never reshuffles between two equal rows.

Settled-last belongs to `outstanding` alone. Under the other four the merchant has named the
question he is asking, and a settled customer sorting away from where his name or his date puts him
would be the answer to a different one. Settled rows stay visible and dimmed in all five (P7).

The choice is device-local in `app_state.customer_sort` and survives a restart. It applies to the
unfiltered list only: search results stay in `outstanding` order, and the removed-customer history
stays A–Z, because both are already answering a question the merchant asked in the same gesture.

### 7.8 Duplicate customers

Checked on the client, against the **active** customers of the same shop, before the write:

- **Same name** — a warning. The merchant is told who already exists and may open that customer,
  save anyway, or cancel. Comparison ignores case and **all** spacing, so `Ram Kumar`, `ram  kumar`
  and `RamKumar` are one name. Deliberately wider than equality: this is a prompt the merchant can
  overrule, so a near-miss it catches costs one tap and a near-miss it does not costs a split
  ledger. SQLite's `lower()` folds ASCII only, which is the whole of the problem — Devanagari has
  no case to fold.
- **Same `phone_e164`** — a refusal. The merchant may open the existing customer or cancel; there
  is no save path. Exact match on the stored E.164 string.

Deleted customers are excluded from both, deliberately: invariant 3 keeps a removed customer
forever, and matching against one would block a merchant with a row he can no longer see. The scope
is one shop — the same customer in two shops is two ledgers. On the edit form the customer being
edited is excluded from both checks, so re-saving an unchanged row cannot collide with itself.

Server-side this is not enforced and is not a constraint: §6's push is idempotent on client-
generated UUIDs (invariant 4), a uniqueness constraint would reject a legitimate offline write that
has nowhere to go back to, and two merchants' shops are not comparable anyway.

---

## 8. Statements, export, WhatsApp

### 8.1 Statement PDF — generated on the device

Rendered with Android `PdfDocument`. Deliberately client-side: no server cost, works offline, and no ledger data leaves the phone to be formatted.

- **Customer statement** — the shop name as the page heading, city and generation date beneath it, then the customer name as a secondary heading, opening balance, all `active` entries with date, a labelled Note column/value, direction and amount, then the closing balance. `superseded` and `deleted` rows are excluded from the shared PDF. The shop leads because a statement is a document *from a shop*;
- **Shop summary** — period totals plus a per-customer outstanding list.
- Written to `cacheDir/statements/`, shared through `FileProvider`, cleared on app start.

### 8.1a In-app preview

Every PDF this app generates opens in an in-app viewer before it can be shared, and the share action
lives on that screen. Built on `android.graphics.pdf.PdfRenderer` — API 21, no dependency, no
permission. The route carries a directory key (`statements` or `exports`) and a file name, never a
path: the destination is reachable by a restored back stack, and one that opened an arbitrary path
would read any file the app can.

### 8.2 WhatsApp intents

Send to a specific number — no permission, no server:

```kotlin
Intent(Intent.ACTION_VIEW,
  Uri.parse("https://wa.me/${e164NoPlus}?text=${Uri.encode(message)}"))
```

Share the PDF — chooser, or `setPackage("com.whatsapp")` when installed:

```kotlin
Intent(Intent.ACTION_SEND).apply {
  type = "application/pdf"
  putExtra(Intent.EXTRA_STREAM, fileProviderUri)
  putExtra(Intent.EXTRA_TEXT, message)
  addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
```

Message bodies are selected from the same signed closing balance the PDF renders:
`statement_whatsapp_message` when the customer owes the merchant,
`statement_whatsapp_message_payable` when the merchant owes the customer, and
`statement_whatsapp_message_settled` when neither owes the other. If WhatsApp is absent, fall back
to the system chooser and show `statement_no_whatsapp`. Exact copy lives in `strings.xml`.

### 8.3 Export bundle

**Generated on the device**, from the local mirror. `GET /v1/account/export` is documented above and deliberately not implemented in v1: §8.1's reasoning for the statement PDF applies here word for word — no server cost, works offline, and no ledger data leaves the phone to be formatted — and invariant 12 puts the `superseded` and `deleted` rows this bundle requires on the device already. Two producers of one format would drift, which is the argument that settled §7.3.

**Three formats, one bundle.** The merchant chooses JSON, PDF or `.xlsx`, and all three are rendered
from a single in-memory bundle built by one pass over the local mirror — the same argument that
refused a server-side producer applies to three renderers reading three sets of queries. They share
a file stem (`ledger-<date>`) and all land in `cacheDir/exports/`. The `.xlsx` is written directly as
an OOXML ZIP with `java.util.zip` and adds no dependency; one worksheet per shop, amounts as numeric
cells in rupees, dates as real date cells. The PDF and the workbook both carry the full record with
`superseded` and `deleted` rows marked in a remarks column.

The JSON is the pinned contract and is a single document:

```json
{ "exported_at": "...", "format_version": 1,
  "account": { "owner_name": "...", "phone_masked": "...", "created_at": "..." },
  "shops": [ { "id": "...", "name": "...", "city": "...",
               "customers": [ { "id": "...", "name": "...", "phone": "...",
                                "entries": [ { "id": "...", "direction": "given",
                                               "amount_paise": 25000, "entry_date": "2026-07-22",
                                               "note": "...", "kind": "normal",
                                               "status": "active" } ] } ] } ] }
```

Includes `deleted` and `superseded` rows — this is the merchant's full record, not a filtered view. Photos are excluded from the JSON and attached separately if present.

---

## 9. Photos

- Client resizes to max 1280 px on the long edge, JPEG quality 75, hard cap **200 KB**. Server rejects above the cap with `413 photo_too_large`.
- Slots and limits: `owner` max 1 per account; `nameboard`, `inside`, `inventory` max 2 each per shop.
- Base64 at the API boundary; **binary in `MEDIUMBLOB`**, never base64 in the column.
- **Upload uses the same durable outbox** as ledger writes, with op `upload_photo`. It survives an app kill, retries with the same backoff, and never blocks the entry or screen it belongs to. Bytes are staged in `filesDir/pending_photos/` and deleted once the server confirms.
- **The outbox row is a pointer, not the bytes**, and the transport is `POST /v1/photos` — not the `/sync/push` batch. `delete_photo` dispatches to `DELETE /v1/photos/{id}`. See §3.4.
- **An upload waits for its parent** — the shop for `nameboard`, `inside` and `inventory`, the account for `owner`. Leaving the push batch also leaves §6's insertion-order guarantee, and `POST /photos` has no `missing_parent` to answer with, so a photo whose shop has not yet synced is held in the queue rather than sent or dropped.
- `storage_kind` exists so moving to S3 later is a per-row migration, not a schema change.
- Sources: the gallery and the camera, offered together in **one system chooser** — `ACTION_GET_CONTENT` for `image/*` with the resolved `ACTION_IMAGE_CAPTURE` activities added as `EXTRA_INITIAL_INTENTS`, returned through an `ActivityResultContract` like every other picker. Neither source needs a permission. Amended 2026-08-02; it was two separate contracts behind an app-drawn "take or choose" dialog, and the dialog was the app reimplementing a sheet Android already draws.
- **Restore.** Photos are not part of `/sync/pull`. After a restore the app calls `GET /v1/photos` for the manifest, then fetches each one lazily on first display and caches it locally. A photo that fails to fetch shows a placeholder and retries — it never blocks a screen.

---

## 10. Event catalogue

Complete for v1. Anything not listed does not get logged. `props` is a flat JSON object.

The client asserts each event's props against this table exactly and drops a mismatch. That is a
real guard and it has caught a real defect — `export_generated` was emitted with `format` against a
catalogue entry that declared no props, and every one of those events was silently discarded until
2026-08-04. When a call site and this table disagree, decide which is right and fix that one; do
not relax the assertion.

| Event | Props |
|---|---|
| `app_open` | `cold`, `locale` |
| `onboarding_screen_view` | `index` |
| `onboarding_complete` | — |
| `language_changed` | `from`, `to` |
| `shop_created` | `has_city` |
| `shop_renamed` | `has_city` |
| `shop_switched` | — |
| `customer_created` | `has_phone`, `has_opening_balance` |
| `customer_updated` | `name_changed`, `phone_changed` |
| `customer_phone_added` | `source` (`typed` / `contact_picker`) |
| `customer_deleted` | `had_balance` |
| `customer_duplicate_warned` | `field` (`name` / `phone`), `outcome` (`saved` / `opened` / `cancelled`) |
| `customer_sort_changed` | `sort` |
| `entry_created` | `direction`, `has_note`, `note_source`, `backdated_days` |
| `entry_edited` | — |
| `entry_deleted` | — |
| `entry_reversed` | — |
| `search_used` | `result_count` |
| `summary_viewed` | `period` |
| `statement_shared` | `scope` (`customer` / `shop`), `channel` |
| `nudge_shown` | `trigger` |
| `nudge_dismissed` | `trigger` |
| `nudge_accepted` | `trigger` |
| `otp_requested` | `purpose` |
| `otp_verified` | `mode` |
| `otp_failed` | `reason` |
| `restore_prompt_shown` | `requires_otp`, `confidence`, `probe_build_fp`, `probe_model`, `probe_first_install_at`, `matched_device_id` |
| `restore_accepted` | — |
| `restore_declined` | — |
| `conflict_shown` | — |
| `conflict_resolved` | `choice` |
| `photo_added` | `slot` |
| `photo_removed` | `slot` |
| `owner_name_changed` | `had_previous` |
| `owner_photo_changed` | `action` (`added` / `removed`) |
| `analytics_consent_changed` | `enabled` |
| `tips_shown` | — |
| `tips_step_view` | `index` |
| `tips_completed` | — |
| `tips_skipped` | `index` |
| `referral_shared` | — |
| `export_generated` | `format` |
| `update_blocked` | `app_version` |
| `sync_failed` | `attempts`, `reason` |
| `account_delete_requested` | — |

Queued locally, batched with sync, max 50 per request. Best-effort: dropped after 3 attempts and never surfaced to the merchant. The default-enabled Settings control in §2 gates both queue insertion and upload. Opt-out deletes every queued event in the same transaction as the preference write; opt-in never recreates events from the disabled period.

`restore_prompt_shown` remains the server-side exception: unauthenticated `bootstrap/probe` cannot read a device-local flag, and the frozen probe contract does not carry one.

**Play Data Safety for this pipeline only:** App activity → App interactions is collected for Analytics, linked to the merchant through `app_event.account_id`, not processed ephemerally, not shared with third parties, and optional because Settings can disable it. The full declaration remains open for ledger sync, OTP phone number, the device fingerprint and GAID/install referrer.

---

## 11. Attribution and referral

**Referral code.** 6 characters from `ABCDEFGHJKLMNPQRTUVWXYZ2346789` — no `0/O`, `1/I`,
`5/S`. Case-insensitive on input, uppercase on display. Generated at `bootstrap/create`, retried
on collision up to 5 times.

**Attribution.** Play Install Referrer is read once on first launch and posted with `bootstrap/create`. If the referrer string contains a known code it is written to `account.referred_by`. GAID is read only if the `AD_ID` permission is declared and the user has not opted out; nulls and all-zeros are handled and stored as null.

**Counting referrals.** `session/validate` returns `account.referred_count` — `COUNT(*)` over `account.referred_by` matching this merchant's code. It is **never** derived from `attribution`, which is the isolation rule below applied to the one query most likely to break it. `refer_installs` renders only above zero; a merchant who has referred nobody is shown the code and the share button and nothing else.

**No rewards, ever.** Referral is measured, not paid.

**Isolation rule.** `attribution` is never joined to `account`, `entry`, or any other ledger data. Enforce it in code review, not just intent.

---

## 12. Version gate

```
onColdStart: cfg = GET /v1/config?app_version=X
  failure                        -> proceed (FAIL OPEN)
  X < cfg.min_supported_version  -> blocking screen, Play deep link, no dismiss
  X < cfg.latest_version         -> dismissible prompt, In-App Update flexible flow
  else                           -> proceed
```

Keep `min_supported_version` at about current minus five. Hard blocks are for security and data-integrity fixes only.

`feature_flags` is a flat string→bool map, read-only in v1, so features can be dark-launched without a release.

**The client persists the last known good map.** A successful `/config` stores the whole map as JSON in the device-local `app_state` table under the key `feature_flags` and exposes it; a failure, a timeout or no network **keeps the previous map** rather than clearing it, so yesterday's flags govern today's offline launch. A device that has genuinely never fetched — first launch, no signal — exposes an empty map. Malformed stored JSON degrades to empty rather than crashing.

**An absent key falls back to a compile-time default.** A lookup takes a key and its default, so the app is correct against a backend that has never set the flag, and the operator's action is to switch a flag *off*. Keys are constants in one place, so a typo is a compile error rather than a silent `false`.

A lookup is an instant local read. Invariant 7 is what governs here: it never suspends on the network, never blocks a screen and never shows a dialog. `app_state` is device mechanics under invariant 12 and is correctly lost on a device change — it does not sync.

| Key | Compile-time default | Effect when `false` |
|---|---|---|
| `account_closure_enabled` | `true` | §15's Settings row is absent and its route is unreachable |
| `customer_sort_enabled` | `true` | §7.7's sort control is absent; the list stays in P7's default ordering |
| `tips_enabled` | `true` | §12a's coach marks never appear; nothing else about first open changes |
| `duplicate_customer_check_enabled` | `true` | §7.8's warning and refusal are both skipped; the form saves as it did before |

`feature_flags` reaches the app through the single cold-start `/config` call §12 already makes. There is no second call, no timer and no background worker.

### 12a. Remote settings

`feature_flags` answers yes/no and nothing else. `settings` — a flat string→**string** map in the same `/config` response, added 2026-08-04 — carries the knobs that are a list, a number or a duration, so changing one is an operator action rather than a release.

It rides the identical machinery: stored whole as JSON in `app_state.remote_settings` on success, **kept as-is** on failure, timeout or no network, empty on a device that has never fetched, and degraded to empty rather than crashing on malformed JSON. Reads are instant, local and non-suspending. Invariant 7 governs both maps equally — a `/config` that never answers must never cost a merchant his ledger.

**Every key is read through a typed accessor with a compile-time default.** A missing key, a blank value, a value that will not parse and a value that parses to something the build cannot honour all resolve to the default. That is four ways to be wrong and one behaviour for all of them, which is what makes a bad value in the operator's console a no-op instead of an outage.

| Key | Type | Compile-time default | Meaning |
|---|---|---|---|
| `enabled_locales` | CSV of BCP-47 tags | `en,hi` | Which languages the picker offers |
| `customer_sort_options` | CSV of §7.7 keys | all five | Which orderings the sort control offers |
| `tips_max_steps` | integer 1–6 | `5` | How many coach marks §12a shows |

**What this cannot do is ship a language.** Invariant 11 puts every user-visible string in `res/values-*/`, so translations are in the APK. A tag in `enabled_locales` that this build has no resources for is dropped on arrival, and a list that resolves to nothing at all falls back to English — invariant 9's default is the one language `values/` always has, and an empty picker is not a state the app is allowed to reach. So the server may withdraw Hindi after a bad review, or hold it back to a cohort, without a release. It cannot add Marathi to a build that has no Marathi strings.

The same rule generalises: `settings` tunes behaviour the binary already contains. A key naming something the build cannot do is inert by construction, which is why an old install reading a new key is safe and why §3's permanent long tail of old app versions costs nothing here.

---

## 12b. First-open tips

The first time the khata screen is reached after P2's shop setup, a dimmed overlay spotlights five real controls in turn — the shop name in the header, the search field, the add-customer button, the hisaab tab, the profile avatar — one line of copy each.

Skip is on every step and ends the sequence permanently; so does finishing it. `app_state.tips_completed` is written either way and is never cleared, so the sequence shows once per device and never again. Device mechanics under invariant 12: a merchant restoring onto a new phone does not see them, which is correct — his khata arrives full and he has used the app before.

Gated by `tips_enabled` (§12), capped at `tips_max_steps` (§12a). It spotlights only controls that already exist and never navigates; §6.1 counts every screen before the first entry as a place people are lost, which is why this is an overlay on the destination rather than a screen in front of it.

---

## 13. Nudge engine

State lives in local `nudge_state`. The server is not involved.

| Trigger | Condition |
|---|---|
| `day_2` | 2 days since `onboarding_complete` |
| `after_10th_entry` | The tenth ordinary entry across all shops is recorded; superseded edit history is not another submission |
| `day_7` | 7 days since `onboarding_complete` |
| `settings_banner` | Always visible in settings; not rate-limited |

Rules: each automatic trigger is shown at most once, at most two automatic nudges are shown in
total, and consecutive automatic nudges are at least 72 hours apart. When several triggers are
overdue, the earliest due instant wins; enum order breaks an exact tie. Claiming and cap checks are
one local Room transaction. The engine is never blocking, never a launch interstitial, and writes a
permanent local disable marker once `phone_verified_at` is set. The Settings card remains available
while unverified and is outside every automatic cap. Copy is `settings_secure_title` /
`settings_secure_body` — never "back up your data". Analytics follows the local state change and
failure can never affect the nudge.

---

## 14. Formatting

**Money.** Always through one formatter. Indian grouping: `₹1,23,456`. Paise shown only when non-zero. Never string-concatenate a currency symbol.

```kotlin
NumberFormat.getCurrencyInstance(Locale("en", "IN"))
```

**Dates.** `entry_date` is a local calendar date with no timezone — store and transmit as `yyyy-MM-dd`, never as an instant. Display uses the `date_*` relative strings under 30 days, then `d MMM` (`22 Jul`), adding the year only when it is not the current year.

**Timestamps.** `client_ts`, `created_at` and all others are UTC instants, ISO-8601 with `Z`.

**Numerals.** Western Arabic digits in every locale, including Hindi.

---

## 15. Closing a khata

**Nothing is ever permanently deleted, accounts included — invariant 3.** Closing a khata is a
*request*: the app captures why, sends it, signs the handset out and clears the local mirror. A
operator reviews it afterwards. No job, no timer, no expiry, no cascade.

1. The app offers `closure_reason_*` — one required reason from the five codes below — and an
   optional note of at most 500 characters. The export is offered first, unchanged.
2. `POST /v1/account/closure-request { reason_code, reason_note? }` writes one
   `account_closure_request` row and returns 204. `reason_code` is one of `not_using`,
   `using_another_app`, `business_closed`, `privacy_concern`, `other`; an unknown code is
   `400 validation_failed` through §3.1's envelope. The note is trimmed, capped and never echoed
   back to the merchant. Rate-limited per §3.2.
3. The same request sets `status='pending_delete'`, stamps `delete_requested_at` and deactivates
   every active device with reason `account_deleted`. On the 204 the app clears local storage and
   Block Store, then returns to bootstrap. Nothing on the server is destroyed — the account, its
   shops, customers, entries, photos and attribution all remain exactly as they were.
4. **A 7-day window in which the merchant can cancel his request.** Signing in with the verified
   phone inside it sets the account back to `active` and clears `delete_requested_at`; his ledger is
   still there because it never went anywhere. Nothing expires at the end of the window and nothing
   is erased after it — the account simply stays `pending_delete` until a person looks at it.
5. **An operator reviews the request and sets `account.status='deactivated'` by hand.** No
   endpoint, service, job or migration writes that value. This is the whole of the review step.
6. The Settings entry point is gated on the `account_closure_enabled` feature flag (§12), default
   `true`. With the flag `false` the row is absent from Settings and the route is unreachable.
7. `DELETE /v1/account` is retained unchanged for the permanent long tail of old app versions
   ([`CONVENTIONS.md`](CONVENTIONS.md)). It behaves exactly as step 3 does and destroys nothing. The current app does
   not call it.

---

## 16. Environments

| | Local | Staging | Production |
|---|---|---|---|
| API base | `http://10.0.2.2:8000/v1` | `https://api.staging.example.com/v1` | `https://api.example.com/v1` |
| DB | Docker MySQL 8 | Managed MySQL 8 | Managed MySQL 8 |
| Build type | `debug` | `staging` | `release` |
| App id suffix | `.debug` | `.staging` | — |
| OTP | fixed code `123456` | MSG91 test route | MSG91 live |
| Logging | verbose | verbose | errors only |

Three Gradle build types so all three install side by side. Base URLs come from `buildConfigField`, never hardcoded. No secrets in the repo — CI injects them.

---

## 17. Module structure

```
app/
  di/                    hilt modules
  data/
    local/               room entities, daos, database, outbox
    remote/              retrofit api, dtos, auth + version interceptors
    repo/                Account, Shop, Customer, Entry, Sync, Photo, Event
    identity/            TokenStore (EncryptedSharedPreferences + BlockStore), DeviceInfo
  domain/                models, balance calc, repayment-cycle calc, formatters
  ui/
    onboarding/ khata/ customer/ entry/ summary/ settings/ restore/ otp/
    components/          LedgerHeader, AmountText, AvatarCircle, EmptyState, NudgeCard, SyncChip
    theme/               Color.kt, Type.kt, Theme.kt   <- from docs/ARCHITECTURE.md
  platform/
    pickers/             ContactPicker, PhotoPicker, CameraCapture, SpeechInput
    pdf/                 StatementRenderer
    share/               WhatsAppShare, FileProviderShare
    attribution/         AttributionGateway (+ PlayReferrerAdapter)
    update/              VersionGate, InAppUpdate
  i18n/                  res/values/strings.xml, res/values-hi/strings.xml
```

All four system pickers return via `ActivityResultContracts`. **The manifest declares only `INTERNET` and `ACCESS_NETWORK_STATE`**, plus `AD_ID` if GAID is collected.

```
api/
  routers/               bootstrap, session, otp, sync, shops, photos, account, events, config
  services/              identity, sync, ledger, otp (MSG91), photos, attribution, export
  models/                sqlalchemy
  schemas/               pydantic
  core/                  config, security, deps, ratelimit, errors
  tests/                                              # no jobs/ — nothing is ever hard-deleted (§15)
```

---

## 18. Build phases

Each phase must run and be testable before the next begins.

| Phase | Scope | Done when |
|---|---|---|
| 0 | Scaffold, docker MySQL 8, Compose theme from brand tokens, `strings.xml`, build types | App builds in all three variants and shows a themed screen |
| 1 | Backend: schema, bootstrap probe/create, session/validate, config, error envelope | Postman issues a token and validates it; errors match §3.1 |
| 2 | App: TokenStore, Block Store, bootstrap on cold start | Reinstall on the same device silently restores |
| 3 | Local ledger: Room, customers, entries, opening balance, balances, search | Fully usable offline with no backend |
| 4 | Sync: outbox, push, pull, sync chip | Kill network mid-use, restore, data reconciles exactly once |
| 5 | Restore flows: probe match, claim, flap cap, conflict | Every row of the survival matrix behaves as documented |
| 6 | OTP: send, verify, attach, restore, change number, collision UI | New device with a number recovers the khata |
| 7 | Screens: onboarding, shop setup, home, entry, customer, summary, settings. Plus `upsert_account_profile` end to end — §3.4 gave it no phase, and settings is the screen that writes it | Matches the spec screens; clean under `en-XA` |
| 8 | Statements, export, photos, referral, delete account | End to end |
| 9 | Version gate, event catalogue, attribution, Play Integrity logging | Config-driven block works; events land in `app_event` |

---

## 19. Testing focus

Where the bugs will actually be:

- Bootstrap decision tree — one test per branch in §4.4
- First-ever offline bootstrap: clear app data, disable all networks and assert local account/shop creation reaches onboarding without a token, phone, OTP or permission; kill/restart and assert the same ids and rows remain
- First reconnect: name the shop and write a customer and entry offline, reconnect to the local Docker API, and assert the supplied account/shop ids link once before the queued shop/customer/entry ops land
- Repeated reconnect: repeat probe/create and sync with the same pending token and op UUIDs; expect one server account, one first shop, one customer and one entry
- Bootstrap link conflict: pre-own one supplied account id, shop id or token hash with a different combination; expect `409 sync_conflict`, no server mutation and every local row/outbox op retained
- Fingerprint: null and empty SSAID must return `match_found: false`, never a match
- Confidence: same SSAID with a different `build_fp` must return `weak` and put "start fresh" first — on **every** probe, not only the first, since probe no longer writes back to `device`
- Masking: assert the probe response contains no customer name, no amount and no full phone number
- Idempotency: push the same entry UUID three times, expect one row
- Rotation: claim on device B, assert device A gets `401 token_rotated`
- Rotation without claim: validate the same token from a second SSAID, assert a new token comes back and the first device gets `401 token_rotated` — the cloud-restore case, §4.5
- Rotation with no SSAID: validate with a null or empty SSAID, repeatedly, and assert nothing ever rotates
- Flap cap: four claims in an hour, expect `429 rotation_flap`; four rotations *split across*
  claim and validate, expect the same; then verify by OTP on a capped phone account and assert the
  recovery succeeds while that OTP rotation contributes to the next claim/validate cap
- SSAID-only claim against an account with a verified phone: expect `401` and no token, however strong the match (I8)
- Identity change: claim or create an account whose id differs from `app_state.owning_account_id`, assert the previous mirror is gone and nothing of it renders under the new khata
- Sign-in collision: local data plus an existing phone account, expect `mode='conflict'` and no merge
- Offline: 50 entries with no network, reconnect, assert all 50 land exactly once
- Offline dependency order: create a customer and three entries against it with no network, reconnect, assert the customer lands before the entries and none are rejected
- `missing_parent`: push an entry whose customer op was dropped, assert only that op is rejected and the rest of the batch applies — then run it through to the 5-strike drop and the full re-pull, and assert the local row is still there afterwards
- **Full-restore completeness:** build a shop with customers, entries, edits, deletions, reversals, an opening balance and photos; wipe the device; sign in by OTP; assert every row and every photo returns, including `superseded` and `deleted` ones
- Balance maths across edit, delete and reverse chains
- Average repayment: fewer than two settled cycles must hide the row, not show zero
- Indian digit grouping and paise rounding at boundary values
- `entry_date` across a midnight boundary and with a wrong device clock
- Nudge clock boundaries: one millisecond before and exactly at day 2, day 7 and the 72-hour gap;
  each trigger once, two total, backward clock, permanent verification disable and deterministic
  overdue ordering
- Nudge process restart and concurrent claim: a shown trigger survives database reopen and many
  collectors produce one persisted display
- Rapid concurrent entry saves: one local row, one outbox/remote mutation and a visible in-flight
  button state even when analytics insertion fails
- Deterministic large ledger fixture: at least 100 parties and 1,000 entries; scroll every customer
  and hot-customer entry page, search, and assert no DAO page exceeds its requested bound
- **Closure request destroys nothing:** submit one, then assert the account row is still there at
  `pending_delete`, its shops, customers and entries are all present and unchanged, and
  `account_closure_request` holds one row carrying the submitted code and note. An unknown
  `reason_code` is `400 validation_failed`; a second request from the same account is accepted and
  produces a second row; the `deactivated` enum value round-trips
- Feature flags survive a process restart; a failed `/config` leaves the stored map intact rather
  than clearing it; an absent key returns the supplied compile-time default; malformed stored JSON
  degrades to empty
- Devanagari rendering at every text size, including the largest amount
- **Pseudolocale (`en-XA`) on every screen.** Hindi lands after the English build, so layouts must be verified against inflated text before real translations exist. Part of the definition of done for every UI phase.

---

## 20. Non-goals for v1

No multi-device sync. No conflict resolution beyond the explicit sign-in choice. No push notifications. No third-party analytics SDK. No GST invoicing. No supplier ledger. No username login. No server-side search. No S3. No reminders. No payment collection.
