# Harbour

Harbour is an Android app for a supply room. One phone on a stand records who takes and returns which item: people tap their ID card, scan the items' labels, and tap again to confirm. It works offline and syncs to a Directus server when it can.

- **How to use the app:** [Docs/info/Harbour User Guide.md](Docs/info/Harbour%20User%20Guide.md)
- **Database and server:** [Docs/database/README.md](Docs/database/README.md) and [Docs/database/SERVER.md](Docs/database/SERVER.md)
- **Design:** [Docs/design/](Docs/design/)

## How it works

- **Offline first.** The phone keeps its own database (Room). Every change is saved there first and queued in an outbox, then sent to Directus in order. Nothing is lost while the network is down. The status line on the start screen says whether the phone is synced, waiting, offline or has a problem.
- **The phone talks to Directus directly** with its own login (one per phone, so a lost phone can be switched off). A Harbour server between the two is planned for when there are more devices.
- **People and cards come from the company's existing records.** Harbour only reads them; it writes only to its own tables.
- **Nothing is deleted.** Removed items are marked unavailable and kept for history and exports.
- **Everything is traceable.**
  - Every change from a phone is kept in the sync ledger: who, what, when, and the result.
  - Sessions, item registrations, removals and restores, role and status changes, and sync conflicts also get audit-log entries.
- **Privacy:**
  - Screens show short names ("Mark G."), and full names appear only in admin search while online.
  - Card numbers are never shown.
  - The phone's card list holds only HMAC-SHA256 hashes of card numbers. The key lives in the Android Keystore and never leaves the phone.

## Project layout

| Folder | What's in it |
|---|---|
| `app/` | The Android app (Kotlin, Jetpack Compose, Room). |
| `app/src/main/java/com/vertex/harbour/feature/` | One folder per screen: idle, session, register, removeitem, attention, people, export, connect, adminchoice. |
| `app/src/main/java/com/vertex/harbour/core/` | Data, sync, NFC and the shared UI components and theme. |
| `backend/` | The future Harbour server (Ktor). Not used yet. |
| `Docs/` | User guide, database and server notes, design. |
| `tools/` | Build helpers, e.g. design tokens to Compose. |

## Building

Requirements: JDK 21 and the Android SDK (compileSdk 34, minSdk 26).

```sh
./gradlew :app:testDebugUnitTest      # unit tests
./gradlew :app:assembleDebug          # APK at app/build/outputs/apk/debug/app-debug.apk
```

Two settings files are read at build time and baked into the APK. **Neither is ever committed.** Point to them from `local.properties` (also git-ignored):

```properties
harbour.connectionFile=C:/path/outside/the/repo/harbour-connection.env
harbour.companyFile=C:/path/outside/the/repo/harbour-company.json
```

### Connection file (`harbour.connectionFile`)

Plain `KEY=VALUE` lines:

```properties
DIRECTUS_URL=http://<server address>
DIRECTUS_TOKEN=<this phone's key>
```

- Use the server's IP address or a full network name. A bare machine name won't resolve on the phones.
- Without this file the app still builds, and an admin enters the address and key on the **Connection** screen.

### Company settings (`harbour.companyFile`)

One JSON file per company. Copy [`harbour-company.example.json`](harbour-company.example.json) (made-up values) and fill it in:

| Field | Meaning |
|---|---|
| `company.name`, `company.placeLabel` | Shown in the app; `placeLabel` appears at the bottom of the start screen ("Acme · Tool room"). Use `null` to hide it. |
| `tablePrefix` | Prefix of Harbour's own tables in Directus. |
| `labelPrefix` | Prefix of printed item labels (e.g. `INV`). QR codes starting with it are refused. |
| `people.holders`, `people.cards` | Where the company keeps people and ID cards: collection and column names, and which status value means active. |
| `cardRules` | How the phone's NFC reading is turned into the stored card number. Known rules: `WIEGAND26_LE`, `UID32_LE`, `UID32_BE`. |
| `nameTags` | Words stripped from names before display (e.g. `Trainee`). |

- Without this file the build uses the example and warns.
- A file that has a missing field, an unknown card rule, or anything that looks like an address, key or PIN field fails the build. The error names the field, never its value.

## Security notes

- **The APK contains the server address and the phone's key.** Anyone with the file can read them. Treat the APK like a key: don't email it or leave it in shared folders, and build one APK per phone so each can be switched off on its own.
- **Use https when it's available.** Over `http://` the key and data travel unencrypted on the network. The app allows http for now and shows a "Not encrypted" note.
- **Keep secrets out of the repo:** no addresses, keys, passwords, real names or card numbers in anything committed.

## Status

This is a debug build under test. Still to do before production:
- a signed release build with code shrinking
- crash reporting
- https
- showing refused or conflicting changes to admins in the app
- syncing sessions between phones
