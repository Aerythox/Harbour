# Harbour redesign plan

Sue (UI/UX), December 7, 2026. Written for the Harbour team: the user, Moe and Bradley.

Context: the user decided on December 7 to go back to a server-based system with the real database, keep the core features, and do a large redesign led by Sue, with one rule above all: **the system must be consistent**. This plan covers how the phone app and the web dashboard will look and behave, which known components to use, the tools needed, and what "deployment ready" means for the UI.

## 1. Direction

- **Calm, confident, readable at arm's length.** The phone sits on a stand. People glance at it while holding an item, so the screen must be understood in about a second.
- **Not grey.** The app gets a real brand palette from one seed colour, "harbour teal", with a warm accent ("buoy orange") for things that need attention. Status colours stay meaning-based and never decorative:

| Meaning | Role | Use |
| --- | --- | --- |
| Taking | green | item goes out |
| Returning | blue | item comes back |
| Warning | amber | odd case, still allowed |
| Error | red | not added / not saved |
| Info | teal tint (replaces grey) | neutral prompt |

- **One family of type.** Atkinson Hyperlegible Next (made for legibility, free on Google Fonts) on both phone and web. Big sizes for what matters: the item just scanned and the time left.
- **Hierarchy on the session screen:**
  1. The item just scanned, large, in its status colour.
  2. The time left, as a ring, not small text.
  3. The two lists, newest first.
  4. The actions: Finish (primary) and Cancel.

## 2. Known components to use

### Phone (Jetpack Compose, Material 3 1.5 "Expressive", stable since the November 2026 release)

| Need | Component |
| --- | --- |
| Screen frame | `Scaffold`, `CenterAlignedTopAppBar` |
| Last scanned item | `ElevatedCard` hero block in the status colour |
| Lists | `ListItem` with a leading status icon and a trailing remove button |
| Session timer | circular / wavy progress indicator as a countdown ring |
| Finish / Cancel | `Button` + `TextButton` in a `ButtonGroup` |
| Store-barcode picker | `ModalBottomSheet` instead of the dialog (easier reach, more rows visible) |
| Confirmations (discard, takeover, first admin) | `AlertDialog` |
| Waiting (opening, preparing export) | `LoadingIndicator` |
| Admin choice | large tonal tiles (`Card` with icon + label), not a stack of plain buttons |
| Counts | `Badge` |
| Icons | Material Symbols Rounded |

### Web dashboard (returns with the server)

Material Web (Google's web components) is in maintenance mode, so the web side should use a well-supported, accessible library themed with **the same tokens**:

- Recommended: **shadcn/ui** (Radix primitives, accessible by default) with Tailwind, with **TanStack Table** for item, session and audit tables. The final choice depends on Bradley's web stack.
- Screens: sign-in, overview (counts, flagged sessions), items (search, filter chips by status, history per item), sessions (resolve expired: Confirm / Restore / Missing), people and cards, export/reports.
- **Update (December 7):** Harbour will probably use the Directus instance shared with iot-temp (sensitive: ask the user before touching it). Directus's own Data Studio may cover plain browsing and editing of items and people, themed with our brand colour and logo. Custom screens would then only be needed for workflows: the overview, custody history and resolving flagged sessions. Risk: raw edits in Data Studio could bypass custody rules, so Directus permissions must make status, holder, sessions and audit_log read-only for humans. Note (Moe): the Directus Administrator role ignores permissions, so Harbour people get a separate "Harbour staff" role, never Directus admin. To be evaluated before designing the web screens.

## 3. Consistency system (the main rule)

1. **One token file** is the single source: colours (light and dark, from the seed), type scale, spacing (4/8 dp grid), corner shapes, motion durations. It is generated to Compose `Theme.kt` and to CSS variables, so the phone and the web can never drift.
2. **One component inventory.** Every notice, card, row and button has one definition and is reused. Nothing is styled ad hoc on a screen.
3. **One copy guide** (already in use; to be written down):
   - sentence case
   - verbs on buttons ("Register item", "Share export")
   - errors as "Couldn't X. Y. Try again."
   - the same word for the same thing everywhere (Taking / Returning, INV label, admin)
4. **The same status colours and icons** on the phone, the web and in exports.

## 4. Tools I need

| Tool | Why | Who sets it up |
| --- | --- | --- |
| **Compose BOM 2026.11.01 / Material 3 1.5** (needs Kotlin 2.2+, compileSdk 37) | Expressive components above; current project is on BOM 2023.08 | Bradley |
| **Roborazzi screenshot tests** | Renders every screen to PNG on the computer (light, dark, large font, picker open, error states) so I can review real screens without a device and catch visual regressions | Bradley sets up, Sue reviews |
| **material-color-utilities** (or MaterialKolor for Compose) | Generates the full light/dark palette from one seed with correct contrast | Sue |
| **Google Fonts + Material Symbols Rounded** | Type and icons above | Bradley |
| **Clickable HTML prototypes** (published as private Claude artifacts) | Lets the user try screens in a browser before code is written, without needing Figma calls | Sue |
| Accessibility Scanner (Android app) + contrast checks in tests | Catches small touch targets and low contrast | User installs it on the stand phone; Sue reads results |
| Optional: Figma paid seat (Professional plan, Full/Dev seat) | Only if the user wants a shared design file for the web dashboard; the Starter plan's MCP limit is too low | User decides |

### What I need from the user

1. Is there a logo or company colour to respect? If not, I'll propose the harbour teal palette.
2. The stand phone's model (screen size) and the supply room's lighting.
3. Who uses the web dashboard, and on what (office PC, laptop)?
4. Three to five people for a 10-minute hallway test of the prototype.

## 5. Deployment ready (UI side)

- **No debug in release:** the DEBUG cards, seed items and debug labels exist only in debug builds; release starts empty and goes through first-admin setup.
- **App identity:** adaptive app icon (with a themed monochrome layer), Android 12+ splash screen, and an app name and version shown on Admin choice.
- **All text in `strings.xml`** with plurals ("1 item" / "N items"), ready for translation.
- **Target API 36.** Google Play has required it for new apps since August 31, 2026. Worth doing even if the APK is installed directly.
- **New with the server: connection states.** Every screen needs a designed answer for "server unreachable" and "slow": what still works, what is queued, and what the person sees. I'll spec this with Moe and Bradley once the server design is settled.

### Connection states (revised December 7: offline-first, user decision)

The phone is the only custody writer, so it saves everything locally and syncs when it can (outbox with op ids, applied once on the server). The phone owns the session timer again. Card taps work offline from a cached card list. The earlier "pause when unreachable" rule is replaced.

- **Rule: what you see is what's recorded on the phone.** Borrowers are never blocked by the connection and never see sync errors.
- **Idle:** the footer status shows a green dot and "Synced", or an amber dot and "Offline · 3 changes waiting". No banner, no sound.
- **In a session:** a small amber "Offline" chip in the top bar; everything else works as normal.
- **Confirmed result, offline:** "Session confirmed. Saved on this phone; it syncs when the connection is back."
- **Never synced (fresh install, empty card cache):** "Harbour needs to connect once to load ID cards." This is the only blocking state.
- **Admin choice (phone):** "Last synced: today at 14:02 · 3 waiting". After 24 h without a sync it turns amber: "Not synced for 1 day. Check the connection: unsynced changes exist only on this phone." Sync issues show as a count, "2 sync issues: see the admin website".
- **Admin website:** a "Needs attention" list at the top of the overview, one card per conflict in plain words, e.g. "Stapler (INV-000004): the phone recorded a return by Robin T. at 14:05, but an admin marked it missing at 14:03." Actions: "Keep the website's change" / "Apply the phone's change", each logged. It also shows the phone's last sync time and card-cache age.
- **Known risks (shown to admins, not borrowers):** a card revoked while offline works until the next refresh. Late confirm uses the phone clock again (mitigated by refusing when the clock went back). Unsynced data is lost if the phone breaks, which is why the sync age is surfaced.

## 6. Order of work

1. **Foundations:** tokens, theme, fonts, icons, screenshot tests (Sue + Bradley).
2. **Prototypes:** clickable HTML prototype of the phone flow, then user review (Sue).
3. **Phone redesign** in Compose, screen by screen, each checked by screenshot (Bradley builds, Sue reviews).
4. **Web dashboard:** prototype, then build (after the server design).
5. **Hallway test**, fixes, then the release build.

The handoff and diagrams describe the on-device design and will be updated once Moe and Bradley settle the server design.
