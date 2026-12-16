# Conventions

Rules the code follows. Code comments refer to this file when a choice is driven by one of them.

## General

- **Local development never touches a real database.** The API runs against the Docker MySQL in
  `api/docker-compose.yml`, bound to `127.0.0.1`. Anything not stood up locally is stubbed.
- **No secrets in the repository**: no keystores, no `.env`, no `local.properties`, no
  service-account JSON. Release builds and deployed environments get them injected.
- Tests are written alongside the code they cover. `ruff` and `ktlint` must pass.

## Android

- **No user-visible string in Kotlin**, including Compose previews. `res/values/strings.xml` is the
  canonical copy; string keys never change once shipped. Previews use empty strings rather than
  sample customer names.
- **Never build a sentence by concatenation.** Use placeholders, because Hindi word order differs.
- **Develop against the `en-XA` pseudolocale.** Hindi runs 15–25% longer than English. Hindi copy
  should get a native-speaker review before it is switched on for users.
- Numerals are always Western Arabic. Rupee values go through the Indian lakh/crore formatter, never
  the platform default.
- **Theme tokens come from [`ARCHITECTURE.md`](ARCHITECTURE.md#design-system)** via
  `ui/theme/Color.kt`, `Type.kt` and `Theme.kt`.
- **API base URLs come from `BuildConfig.API_BASE_URL`**, set per build type, never hardcoded.
- **Zero runtime permissions.** Contacts, photos and camera go through `ActivityResultContracts`.
  The manifest declares only `INTERNET` and `ACCESS_NETWORK_STATE`.
- `versionCode` is monotonic; `versionName` is semver and is what `/config` compares against.
- Debug builds use the fixed OTP `123456`.
- The toolchain is pinned and interlocked: AGP 9 supplies Kotlin (do not apply
  `org.jetbrains.kotlin.android`), and the Kotlin version is bounded by what Hilt can read. Gradle
  needs JDK 17–21.

## API

- Config is environment-driven through `core/config.py`. `.env.example` documents every key.
- Errors use the envelope in [`SPEC.md`](SPEC.md) §3.1: no internal detail, no stack traces, no
  error codes shown to end users.
- Everything is versioned under `/v1`, and old clients keep working: assume a permanent long tail of
  old app versions.
- Schema changes go through Alembic, never by hand.
