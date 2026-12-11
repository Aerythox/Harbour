# Harbour database

Owner: Moe (database). Last updated 2026-12-07. Schema version 1.

> **Moving to the server (Phase 1, 2026-12-07):** the live data now lives on the company Directus server. See [SERVER.md](SERVER.md). This file describes the on-device database, which stays as the behaviour reference until the phone is switched over. The shared values and audit events below still apply everywhere.

Harbour keeps its data in an on-device SQLite database (Room). One phone, mounted on a stand in the supply room, runs the app, so there is no server. This setup is for the testing phase. A database server may replace it later; the notes under "Moving to a server" describe how.

## Where things are

| What | Where |
|---|---|
| Tables (Room entities) | `app/src/main/java/com/vertex/harbour/core/db/Entities.kt` |
| Rules the database enforces (triggers) | `core/db/SchemaRules.kt` |
| Queries (DAOs) | `core/db/Daos.kt` |
| Database setup, debug seed | `core/db/HarbourDatabase.kt`, `core/db/DebugSeed.kt` |
| Session saving (the agreed contract) | `core/data/SessionRepository.kt`, implemented in `RoomSessionRepository.kt` |
| Item and card lookups | `core/data/RoomRepositories.kt` |
| Register items | `core/data/ItemRegistry.kt` |
| Admin export | `core/data/DataExporter.kt` |
| Exported schema (needed for migrations) | `app/schemas/.../1.json`; keep this folder |
| Tests | `app/src/test/java/com/vertex/harbour/core/{db,data}/` |

The file on the phone is `harbour.db`.

## Conventions

- **Ids:** TEXT UUIDs made on the phone. The only exception is `audit_log.id`, an auto-incrementing integer.
- **Times:** INTEGER milliseconds since 1970, in UTC. Only the export's CSV shows local time.
- **Enum values:** UPPER_CASE TEXT, for example `AVAILABLE`.
- **Item codes:** always `INV-NNNNNN`, and case-sensitive.
- **Card UIDs:** uppercase hex.

## Tables

| Table | Columns | Notes |
|---|---|---|
| `users` | id, name, role (USER / ADMIN), status (ACTIVE / INACTIVE), created_at | |
| `id_cards` | id, user_id → users, uid (unique), status (ACTIVE / LOST / REVOKED), issued_at | A user can have several cards. |
| `devices` | id, name, last_seen_at | One row, for this phone. It's kept so a second phone later needs no migration. |
| `items` | id, code (unique), product_barcode, name, status (AVAILABLE / HELD / UNVERIFIED / MISSING), holder_user_id → users, created_at, updated_at, status_changed_at | See the item rules below. |
| `sessions` | id, opener_user_id, device_id, status (OPEN / CONFIRMED / EXPIRED / CANCELLED), opened_at, expires_at, closed_at, confirmed_at, resolved_by_user_id, resolution (CONFIRMED / RESTORED / MISSING) | See the session rules below. |
| `session_items` | id, session_id, item_id, action (TAKE / RETURN), status_at_scan, prev_holder_user_id, scanned_at | Unique on (session_id, item_id). See the session rules below. |
| `audit_log` | id, session_id, actor_user_id, event_type, details (JSON), created_at | Append-only. |
| `label_counter` | prefix ('INV'), last_value | The source of INV label numbers. |

**Items:**
- `code` is the item's Harbour label, always INV-NNNNNN. It is what gets scanned in sessions.
- `product_barcode` is the optional store barcode, kept as reference only. It is not unique.
- `status_changed_at` changes only when the status or holder changes. The export's "since" column reads it.

**Sessions:**
- `closed_at` is set when a session leaves OPEN, for any reason. `confirmed_at` is set when it is confirmed.
- A confirm is "late" when `confirmed_at > expires_at`.
- `session_items` rows are written while the session is still OPEN, as draft lines. A session interrupted by a crash or a restart can then still be expired correctly.
- `status_at_scan` is the item's status when it was scanned. Confirm checks it against the item's current status.

Every foreign key has an index. `items` also has indexes on `status` and `product_barcode`, `sessions` on `status`, and `audit_log` on (event_type, created_at), which is used for "Last export".

## Rules the database enforces

Room cannot declare CHECK constraints or partial indexes, so these rules are SQLite triggers in `SchemaRules.kt`. A broken rule aborts the statement with an error starting `harbour:` and rolls back the whole transaction.

1. **Valid values.** Every enum column accepts only its listed values.
2. **Item codes are labels.** `items.code` must match `INV-[0-9]{6}`. `product_barcode` can't be blank or an INV label.
3. **Holders match status.** `items.holder_user_id` must be set when the status is HELD or UNVERIFIED, and must be empty otherwise.
4. **One OPEN session per device.** This is a trigger rather than a partial index, because a migration would reject an index Room did not declare.
5. **Sessions start OPEN, and close only along valid paths.**
   - OPEN can become CONFIRMED, EXPIRED or CANCELLED.
   - EXPIRED can become CONFIRMED, as a late confirm or an admin resolution.
   - Nothing reopens.
6. **Late confirm within 30 minutes.** EXPIRED → CONFIRMED without an admin is refused if `confirmed_at > expires_at + 30 min`. With `resolved_by_user_id` set, an admin can resolve at any time.
7. **Draft lines are locked once the session closes.** `session_items` can only change while their session is OPEN. This keeps session history from being edited afterwards.
8. **`audit_log` is append-only.** UPDATE and DELETE are refused. There are no database users on a phone, so this trigger stands in for the original plan of "no permission".
9. **Label numbers are never reused.** `label_counter` only counts up and can't be deleted.
10. **Card UIDs are uppercase.** Codes and UIDs are also compared case-sensitively.

**Rules the app enforces instead of the database:**
- **Only the opener's card may confirm.** The tap is recorded in the audit log; there is no "closer" column.
- **The 3-minute timer.** The live countdown uses the phone's uptime clock, so changing the time can't extend a session. Stored times come from the wall clock and are a record only.
- **Clock set back (planned).** The late-confirm screen, not built yet, must refuse when the clock appears to have gone back: `now < max(session.closed_at, newest audit_log.created_at)`.

## How sessions are saved

`SessionRepository` was agreed by Moe and Bradley on 2026-12-07. Each call is one transaction.

- **`open`** first expires any session still OPEN on this phone, which can only be left over from a crash. It then inserts the new session, so a leftover row can never lock the phone.
- **`saveDraft`** runs after every scan and removal.
- **`close(Confirmed)`** refuses with `SessionConflict(itemIds)` if any item changed since it was scanned, and then nothing is saved.
- **`close(Expired)`** never conflicts. It skips changed items and logs each skip.
- **`close(Cancelled)`** changes no items.
- **Retrying `close`** with the same outcome is safe.
- **`expireLeftovers`** runs when the app starts.

What each outcome does to items:

| Outcome | TAKE lines | RETURN lines |
|---|---|---|
| Confirmed | HELD by the opener | AVAILABLE, holder cleared; RETURNED_BY_OTHER is logged if someone else held it |
| Expired | UNVERIFIED with the opener as provisional holder; skipped and logged if the item is no longer AVAILABLE | unchanged |
| Cancelled | unchanged | unchanged |

## Audit events

| Event | Logged when |
|---|---|
| `SESSION_OPENED` | A session opens. |
| `SESSION_CONFIRMED` | A session is confirmed. |
| `SESSION_CANCELLED` | A session is cancelled. |
| `SESSION_EXPIRED` | A session expires. `details.trigger` is CLOSE (explicit expiry: timer or takeover), ORPHAN_ON_OPEN (left over, found by `open`) or ORPHAN_ON_START (left over, found at app start). |
| `EXPIRE_ITEM_SKIPPED` | On expiry, an item no longer AVAILABLE is skipped. |
| `RETURNED_BY_OTHER` | An item is returned by someone other than its holder. `details.prevHolderId` records who held it. |
| `ITEM_REGISTERED` | An item is registered. |
| `FIRST_ADMIN_CREATED` | First-run setup makes the first admin. |
| `DATA_EXPORTED` | An export succeeds. Details hold the file names, the item count and the timezone. |

## Registering items

Every item gets the next INV label when it's registered (user decision, 2026-12-07). The admin may also scan the box's store barcode. It's stored as `product_barcode` and used only to prefill the name and show "you already have 3 of these" (`ItemRegistry.productInfo`).

In a session, scanning a store barcode gives `ItemLookup.StoreBarcode`. The app then resolves it to one of that product's units (user decision, 2026-12-07): with one open unit it's added directly; with several, a "Which one?" picker appears. The chosen unit is added through its INV code, so session lines always point at one physical unit.

## Admin export (backup during testing)

`DataExporter.exportData(admin)` writes two files to the app's private `cache/exports/` folder and deletes the previous export first:
- **`harbour-YYYY-MM-DD_HHMM.db`:** a full copy of the database.
- **`harbour-items-YYYY-MM-DD_HHMM.csv`:** UTF-8 with BOM, CRLF line ends. Columns: `code, name, status, holder, since, product_barcode, item_id`. Cells that could run as spreadsheet formulas are prefixed with `'`.

The `DATA_EXPORTED` row is written only after both files exist, so the .db copy doesn't contain its own export row. `lastExportAt()` feeds the "Last export prepared: …" or "Never exported" line on the Export screen.

`lastExportAt()` means the files were *prepared* on the phone. Android doesn't report whether the admin then shared them, so the screen always shows: "Save or send both files somewhere off this phone. Until then they aren't a backup." Cancelling partway through writes no `DATA_EXPORTED` row.

`itemSummary()` returns the counts by status (total, held, unverified, missing) for the screen's summary card.

**Why the database uses a rollback journal:** the database uses `JournalMode.TRUNCATE`, not write-ahead logging (WAL). With one phone and light writes WAL gains nothing, and without it the `.db` file is always complete after each commit. An export is therefore a plain copy, made inside a write transaction that holds off any writes until it's done.

## First admin (first-run setup)

User decision, 2026-12-07. While no admin exists, the first unregistered card tapped is offered the admin role, after a confirmation in the app (`AdminSetup`).

- `needsFirstAdmin()` is true while there are no ADMIN users of any status. A deactivated admin still counts, so deactivating every admin never reopens setup to whoever taps next.
- `createFirstAdmin(uid, name)` runs after the confirmation. It is one transaction that re-checks there's still no admin and the card is unregistered, then saves an ACTIVE admin, their ACTIVE card and a `FIRST_ADMIN_CREATED` audit row.
- Anyone holding a new card can claim admin on a fresh install. Do the setup before the phone goes on the stand.

## Debug data

Debug builds seed the database once, when the file is created:
- **Users:** "Test User" (card `DEBUG0001`) and "Test Holder" (no card; holds some seed items so "held by someone else" can be tested).
- **No admin:** first-admin setup runs on a fresh debug install as it does in release. The `DEBUG0002` debug button, or a real card, can become the admin.
- **Items:** INV-000001 to INV-000007, including one with store barcode `4800016644801`.

An existing install keeps its old data, including the old Test Admin. Clear the app's data or reinstall to get the new seed. There's no screen yet for adding more users or cards (see "Not built yet").

## Changing the schema

1. Change the entities and increase `version` in `HarbourDatabase`.
2. Write a `Migration`. If it rebuilds a table, it must reinstall that table's triggers (`SchemaRules.install`; every statement is `IF NOT EXISTS`).
3. Never use `fallbackToDestructiveMigration`. This file is the only copy of the custody records, apart from exports.
4. Keep the new exported schema JSON in `app/schemas/`, and add a migration test.
5. Tell Bradley if a repository signature changes, and Sue so the schema diagram can be updated.

## Moving to a server later

The schema is portable on purpose: text UUIDs, UTC integer times, and no SQLite-only column types.

- **What moves to the server:** the INV counter (back to a database sequence), session expiry times, and the sync from the original handoff.
- **Triggers:** each maps to a CHECK constraint, a partial unique index, or a database permission.
- **Initial data:** an export's `.db` file can serve as the initial import.
- **App code:** the server version sits behind the same repository interfaces, so the screens don't change.

## Not built yet

- Late confirm and admin resolution of expired sessions. These will be new repository methods; rules 5 and 6 already guard them.
- Adding more users and cards from the app. Today only the first admin (first-run setup) and the debug seed add them. Decided for later (user, 2026-12-07): a "Register people" screen; several admins allowed; deactivating someone who holds items warns, then allows. No schema change is needed for any of it.
- Migration tests; there's only schema version 1 so far.
