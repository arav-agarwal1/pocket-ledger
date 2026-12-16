# Pocket Ledger

Pocket Ledger is a local-first credit ledger for small shops. A shopkeeper records who owes him what
("gave" and "got" entries per customer) and the app keeps running balances, period summaries,
repayment-cycle stats, shareable PDF statements and full exports. Every screen reads from an on-device
SQLite database, so the app works the same with no signal as with good signal; a FastAPI + MySQL
backend receives the ledger through a durable outbox and holds the off-device copy that lets a
merchant restore onto a new phone. It ships in English and Hindi and asks for zero Android runtime
permissions.

## Features

- **Offline-first ledger.** Shops, customers and entries are written to Room immediately and the UI
  updates from the local database. Nothing waits on the network.
- **Background sync with an outbox.** Every write enqueues an idempotent op. Ops are pushed in
  insertion order in batches of up to 100; pull is incremental by a per-shop version cursor. Retries
  use backoff through WorkManager and survive process death.
- **No accounts to create.** The device mints its own account and first shop on first launch, with
  no network and no sign-up. A phone number with OTP is an optional second credential.
- **Restore on a new phone.** A device fingerprint plus a Block Store token lets a reinstall find its
  ledger again; a verified phone number restores across handsets. Only one device is active per
  account, and token rotation is rate-limited against ping-pong.
- **Append-only history.** Nothing is ever hard-deleted. Edits supersede entries and removals are
  marked, so a statement always shows the full trail.
- **Statements and export.** Customer statements are rendered on the device as PDFs (Android
  `PdfDocument`), previewed in-app, and shared via WhatsApp or the system sheet. Full exports come as
  JSON, PDF or a hand-written `.xlsx` workbook.
- **Money done carefully.** Amounts are integer paise end to end and always formatted with Indian
  lakh/crore grouping.
- **English and Hindi.** Per-app language picker, all copy in `strings.xml`, pseudolocale-clean
  layouts, Devanagari-aware typography.
- **Remote config without releases.** `/config` serves a version gate (hard and soft update), boolean
  feature flags and typed remote settings; every key has a compile-time default and the call fails
  open.
- **Owner and shop photos**, uploaded through the same outbox, resized on device and stored
  server-side.
- **Privacy by construction.** No third-party analytics SDK; a first-party event pipeline with a
  strict catalogue and an in-app consent toggle. Logs never contain names, amounts, phone numbers or
  tokens.

## Tech stack

| Layer | Technology |
|---|---|
| Android | Kotlin, Jetpack Compose + Material 3, Hilt, Room (+ Paging), Retrofit/OkHttp, kotlinx-serialization, Coroutines/Flow, WorkManager |
| Android platform | Block Store, EncryptedSharedPreferences, Play Integrity, Play Install Referrer, in-app updates, Custom Tabs, Downloadable Fonts |
| Backend | Python 3.11+, FastAPI, SQLAlchemy 2, Alembic, Pydantic Settings, `uv` |
| Database | MySQL 8.0 (Docker Compose for local development) |
| SMS | MSG91 (optional; a fixed code is used locally) |
| Quality | pytest + coverage, ruff, JUnit 5 + androidx.test, ktlint, Android lint, JaCoCo |

## Architecture

```
┌──────────────────────── Android app ────────────────────────┐
│  Compose UI ──▶ ViewModels ──▶ Repositories                 │
│                                   │                         │
│                       Room (source of truth for UI)         │
│                       ├─ shops / customers / entries        │
│                       ├─ outbox  (pending ops, ordered)     │
│                       └─ sync_state (pull cursor)           │
│                                   │                         │
│                SyncEngine (WorkManager, backoff)            │
└───────────────────────────────────┼─────────────────────────┘
                                    │ HTTPS, bearer device token
                       ┌────────────▼────────────┐
                       │  FastAPI  /v1           │
                       │  bootstrap · session    │
                       │  sync · otp · photos    │
                       │  account · events       │
                       │  config · health        │
                       └────────────┬────────────┘
                                    │ SQLAlchemy / Alembic
                              ┌─────▼─────┐
                              │  MySQL 8  │
                              └───────────┘
```

**Local-first.** The Room database is the only thing the UI reads. A write updates the relevant row
and appends an op to the `outbox` in the same transaction, then nudges the sync engine. The engine
pushes ops in insertion order (`POST /v1/sync/push`); the server applies each batch in one
transaction, upserts by the client-generated UUID so retries never duplicate, and bumps the shop's
version. Pull (`GET /v1/sync/pull?since_version=…`) is paged and always merges: it never removes a
local row the server did not send.

**Failure handling.** If an op arrives before its parent (for example an entry whose customer has not
synced), the server rejects only that op with `missing_parent`. The client re-enqueues the parent
ahead of it, and after five failed attempts re-pulls the shop and stops sending the op, without ever
deleting the row the merchant sees. Sync state is shown as a small header chip, never a dialog.

**Identity.** On first launch the app creates the account and shop locally with client UUIDs and a
pending token. When the network is available, `POST /v1/bootstrap/probe` checks whether this device
fingerprint matches an existing account (offering a restore), and `POST /v1/bootstrap/create` links
the local identity on the server. Tokens are opaque, stored hashed server-side and encrypted on the
device, and backed up through Block Store.

**Backend.** A flat FastAPI app: `routers/` (HTTP), `services/` (logic), `models/` (SQLAlchemy),
`schemas/` (Pydantic), `core/` (config, security, rate limits, error envelope). All errors use a
single JSON envelope with stable codes; config is environment-driven and refuses a non-local database
in local mode.

More detail: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) (overview and design system) and
[`docs/SPEC.md`](docs/SPEC.md) (the full technical specification that code comments cite as `§n`).

## Repository layout

```
pocket-ledger/
├── android/                 Android app (Gradle, single :app module)
│   └── app/src/
│       ├── main/java/dev/pocketledger/app/
│       │   ├── data/        local (Room, outbox), remote (Retrofit), repo, sync, identity
│       │   ├── domain/      pure Kotlin: money, balances, repayment cycle, statements, search
│       │   ├── platform/    PDF, xlsx, sharing, pickers, locale, integrity, in-app update
│       │   ├── ui/          Compose screens, components and theme
│       │   └── di/          Hilt modules
│       ├── test/            JVM unit tests (JUnit 5)
│       └── androidTest/     instrumented tests (Room, Compose, end-to-end restore)
├── api/                     FastAPI backend
│   ├── routers/ services/ models/ schemas/ core/
│   ├── alembic/             migrations
│   ├── tests/               pytest suite (runs against Docker MySQL)
│   ├── docker-compose.yml   local MySQL 8 on 127.0.0.1:3307
│   └── .env.example
└── docs/
    ├── ARCHITECTURE.md
    ├── CONVENTIONS.md
    └── SPEC.md
```

## Running locally

### Prerequisites

- Python 3.11+ and [`uv`](https://docs.astral.sh/uv/)
- Docker with Docker Compose
- Android Studio (or the Android SDK with platform 37) and a JDK 17–21
- An emulator or device on API 24+

### API

```bash
cd api
cp .env.example .env
docker compose up -d                 # MySQL 8 on 127.0.0.1:3307
uv sync
uv run alembic upgrade head
uv run uvicorn main:app --reload --port 8000
```

Check it:

```bash
curl http://127.0.0.1:8000/v1/health
curl http://127.0.0.1:8000/v1/config
```

Locally no SMS is sent: the OTP is the fixed code from `LEDGER_OTP_FIXED_CODE` (default `123456`) and
the send is written to the log.

### Android app

```bash
cd android
./gradlew installDebug
```

Or open `android/` in Android Studio and run the `app` configuration. The debug build
(`dev.pocketledger.app.debug`) talks to `http://10.0.2.2:8000/v1`, which is the host machine from
the Android emulator. A `staging` build type exists as well; its URL in
`android/app/build.gradle.kts` is a placeholder.

## Configuration

The API reads `LEDGER_*` variables from the environment or `api/.env`.

| Variable | Example / default | Purpose |
|---|---|---|
| `LEDGER_ENVIRONMENT` | `local` | `local`, `staging` or `production`. Local mode refuses a non-local DB host. |
| `LEDGER_DATABASE_URL` | `mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/ledger` | SQLAlchemy URL. |
| `LEDGER_MIN_SUPPORTED_VERSION` | `0.1.0` | Builds below this get a hard update gate. |
| `LEDGER_LATEST_VERSION` | `0.1.0` | Builds below this get a dismissible update prompt. |
| `LEDGER_FEATURE_FLAGS` | `{}` | JSON string→bool map, e.g. `{"account_closure_enabled": false}`. |
| `LEDGER_REMOTE_SETTINGS` | `{}` | JSON string→string map, e.g. `{"enabled_locales": "en"}`. |
| `LEDGER_OTP_FIXED_CODE` | `123456` | Honoured only when `LEDGER_ENVIRONMENT=local`. |
| `LEDGER_MSG91_AUTH_KEY` | *(unset)* | MSG91 key, required outside local mode. |
| `LEDGER_MSG91_TEMPLATE_ID` | *(unset)* | MSG91 template id. |
| `LEDGER_MSG91_SENDER_ID` | *(unset)* | MSG91 sender id. |
| `LEDGER_PLAY_INTEGRITY_PACKAGE_NAME` | `dev.pocketledger.app` | Package name for Play Integrity token decoding. |
| `LEDGER_PLAY_INTEGRITY_CREDENTIALS_JSON` | *(unset)* | Service-account JSON. Unset means integrity checks fail open. |
| `LEDGER_TEST_ROOT_URL` | `mysql+pymysql://root:ledger-root-change-me@127.0.0.1:3307/` | Tests only: root connection used to create the test DB. |
| `LEDGER_TEST_DATABASE_URL` | `mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/ledger_test` | Tests only. |

The Android build reads these optional variables:

| Variable | Purpose |
|---|---|
| `LEDGER_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER` | Play Integrity project number for staging/release builds. |
| `LEDGER_UPLOAD_KEYSTORE`, `LEDGER_UPLOAD_STORE_PASSWORD`, `LEDGER_UPLOAD_KEY_ALIAS`, `LEDGER_UPLOAD_KEY_PASSWORD` | Release signing. All four are required to package a release; debug and staging builds need none. |

The database passwords in `docker-compose.yml` and `.env.example` are throwaway values for a
container bound to `127.0.0.1`. Do not reuse them anywhere real.

## Testing

API (from `api/`, with `docker compose up -d` running; database tests are skipped if MySQL is not
reachable):

```bash
uv run ruff check . && uv run ruff format --check .
uv run pytest
uv run pytest --cov            # with coverage
```

Android (from `android/`, JDK 17–21):

```bash
./gradlew ktlintCheck
./gradlew testDebugUnitTest            # JVM unit tests
./gradlew connectedDebugAndroidTest    # needs an emulator or device
./gradlew lintDebug
./gradlew jacocoDebugUnitTestReport    # coverage report
```

`FullRestoreEndToEndTest` additionally expects the local API on port 8000.

## License

Released under the [MIT License](LICENSE).
