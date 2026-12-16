# Architecture

A short tour of how Pocket Ledger fits together. The full contract (schema, every endpoint, every
algorithm) is in [`SPEC.md`](SPEC.md); code comments reference it by section number, e.g. `§6` for
the sync protocol.

## Invariants

These hold everywhere in the codebase (SPEC §1):

1. Local SQLite is the source of truth for the UI. The app never blocks on the network.
2. One active device token per account. Restoring on a device rotates the token.
3. Nothing is ever hard-deleted: not entries, customers, shops, photos or accounts.
4. The client generates every primary UUID. The server dedupes on them, so retries never duplicate.
5. Advertising identifiers live in their own table and never join ledger data.
6. Zero Android runtime permissions. Contacts, camera and photos go through system pickers.
7. A `/config` failure fails open. A merchant is never locked out of his own ledger.
8. `created_at` is server-assigned and immutable; `entry_date` is client-declared and editable.
9. English is the default language. Other locales are opt-in and never follow the device locale.
10. Money is integer paise end to end.
11. No user-visible string in Kotlin. Everything is in `strings.xml`.
12. Every ledger row is owned by an account and lives on the server. Local SQLite is a mirror.

## Android app

```
dev.pocketledger.app
├── data
│   ├── local      Room database, entities, DAOs, outbox writer
│   ├── remote     Retrofit API, DTOs, auth / version / error-only logging interceptors
│   ├── repo       Account, Shop, Customer, Entry, Photo, Event, Summary repositories
│   ├── sync       SyncEngine, SyncWorker (WorkManager), pull applier, photo outbox ops
│   └── identity   bootstrap coordinator, OTP coordinator, token store, device fingerprint
├── domain         pure Kotlin: Money, balances, repayment cycle, statements, search, nudges
├── platform       PDF statements, xlsx writer, sharing, pickers, locale, integrity, updates
├── ui             Compose screens by feature, shared components, theme
└── di             Hilt modules
```

- **Writes** go through a repository, which updates Room and appends an outbox op in one transaction.
  The UI observes Room via Flow/Paging and updates immediately.
- **Sync** is triggered by every local write, app foreground and connectivity regained, never by a
  timer. Backoff is 2 s, 8 s, 30 s, 2 min, 10 min (capped). The header chip shows
  synced / pending / offline.
- **Ordering** matters: a customer created offline must reach the server before its first entry, so
  ops are sent in insertion order and applied in order inside one transaction per batch.
- **`missing_parent`** rejections are repaired by re-enqueueing the parent first; after five strikes
  the shop is re-pulled and the op (never the row) is dropped.
- **Pull merges.** It upserts what the server sends and never deletes a local row the server did not
  mention.
- **Identity** (SPEC §4): the account exists locally before the first screen. Probe, create, claim
  and validate calls link it to the server, handle restores, and rotate tokens with flap control.
- **Domain code is pure** and covered by JVM tests. Room SQL, Compose screens and the PDF layout are
  covered by instrumented tests.

## API

```
api/
├── main.py      app factory: error envelope, body-size limit, /v1 routers
├── routers/     health, config, bootstrap, session, sync, otp, account, photos, events
├── services/    identity, sync, otp + sender, photos, events, integrity, account
├── models/      SQLAlchemy 2 models
├── schemas/     Pydantic request/response models with explicit bounds
├── core/        settings, DB session, auth deps, security helpers, rate limits, errors
└── alembic/     migrations (schema changes never happen by hand)
```

- **Auth** is an opaque bearer device token; only `sha256(token)` is stored.
- **Errors** always use one JSON envelope with a stable `code`. No stack traces and no internal
  detail reach a client.
- **Rate limits** are keyed by IP and account: OTP sends per phone and per IP, verify attempts per
  challenge, and per-account limits on claim, push, events, photos and closure requests.
- **Config** is environment-driven (`LEDGER_*`). In local mode the API refuses any database host that
  is not local.

## Design system

The UI follows a small, fixed set of tokens (implemented in `ui/theme/Color.kt`, `Type.kt`,
`Theme.kt` and `LedgerVisualTokens`, and guarded by `BrandTokensTest`).

**Principles:** mobile-first, calm and uncluttered, large touch targets, rounded cards, soft shadows,
generous spacing, plain language.

### Colour

```
Primary (amber)     100 #FFECB3  200 #FFE082  300 #FFD54F  400 #FFCA28
                    500 #FFC107  600 #FFB300  700 #FFA000  800 #FF8F00  900 #FF6F00
Neutral             100 #F5F5F5  200 #EEEEEE  300 #E0E0E0  400 #BDBDBD
                    500 #9E9E9E  600 #757575  700 #616161  800 #424242  900 #212121
Supporting          #0745FF
Error               #DA2C38
Success             #0B6E4F
Information         #1E88E5
Alert               #FF9800
```

The app shell background is plain white.

| Role | Colour |
|---|---|
| Primary text (titles, numbers, CTA labels) | #212121 |
| Body text | #424242 |
| Secondary text | #616161 |
| Muted text (dates, metadata) | #757575 |
| Disabled text | #BDBDBD |
| Inverse text | #FFFFFF |

Rules:

- **Amber is an action colour, never a data colour.** Money and statuses use the semantic colours.
- Never invent a grey outside the neutral scale, never use pure black for text, and never use more
  than three text colours on one screen.
- Semantic colours (green, orange, red, blue) are for status only, not decoration.
- Important numbers stand out through size and weight, not brighter colour.
- One primary CTA per screen: amber gradient fill (`#FFCA28 → #FFC107`) with dark text. Secondary
  actions use a soft amber tint rather than grey.
- Alert cards pair a coloured icon with a light tint of the same hue as the card background.

### Typography

| Role | Latin | Devanagari |
|---|---|---|
| Heading | Lora, 24/31 | Tiro Devanagari Hindi |
| Secondary heading | Poppins, 16/24 | Poppins |
| Body / subtext | Poppins, 14/21 | Poppins |

- Lora has no Devanagari, so Hindi headings switch to Tiro Devanagari Hindi.
- Devanagari is set at about 1.5× line height (Latin 1.4×) so matras do not clip.
- Hindi runs 15–25% longer than English: layouts are checked against the `en-XA` pseudolocale.
- Fonts are delivered as Downloadable Fonts rather than bundled, to keep the APK small.
- Numerals are always Western Arabic digits, in every locale, and rupee amounts always use Indian
  grouping (₹1,23,456).
