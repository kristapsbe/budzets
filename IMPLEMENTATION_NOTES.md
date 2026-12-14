# Implementation Notes

Companion to `PROJECT_PLAN.md`. Records decisions, deviations, and open
questions. Keep short; update as phases complete.

## Phase 0 — baseline (2026-10-26)

### Project as found

| Item | Value |
|---|---|
| Modules | single `:app` |
| Package / applicationId | `lv.kristapsbe.budzets` (kept) |
| compileSdk / targetSdk / minSdk | 37 / 37 / 28 |
| AGP | 9.4.1, using AGP's **built-in Kotlin** (no `kotlin-android` plugin) |
| Kotlin | 2.2.10 (resolved KGP; `kotlin.compose` plugin pinned to `kotlin` version) |
| Gradle | 9.6.0 wrapper, daemon JVM toolchain 25, configuration cache on |
| Java source/target | 11 |
| Compose | BOM 2026.02.01, Material 3, activity-compose 1.13.0, lifecycle 2.11.0 |
| Code | template `MainActivity` (Greeting), `ui/theme` (dynamic color, light/dark) |
| Tests | template `ExampleUnitTest`, `ExampleInstrumentedTest` |
| R8 | AGP 9 `optimization {}` DSL; keep rules in `src/main/keepRules/` |
| Android backup | `allowBackup="true"`, backup/extraction rules are empty templates |

Baseline: `./gradlew assembleDebug testDebugUnitTest` → **BUILD SUCCESSFUL**.

Environment note: no JDK on `PATH`. Builds from the CLI need
`export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`.
AVD `Medium_Phone_API_37.0` is available for instrumented tests.

### Decisions

- **Single module**, layered by package (`data`, `domain`, `ui`, `widget`).
  The `domain` package must not import `android.*`, `androidx.*`, or Room.
- **No DI framework.** Manual `AppContainer` owned by a custom `Application`.
- **java.time natively** (minSdk 28), no core-library desugaring needed.
- **Money:** `Long` minor units wrapped in a value class. Fraction digits come
  from `java.util.Currency`.
- **Weekly extrapolation rounding:** compute `W × N` exactly, divide by 7
  once, round HALF_UP to minor units. Daily+weekly → max of the two monthly
  equivalents (one function, `domain/calculation/MonthlyPlanRule.kt`).
- **Drive backup via Storage Access Framework** (`CreateDocument` /
  `OpenDocument`). Google Drive appears as a provider in the system picker.
  The same code path covers local export. No OAuth, no Cloud Console, and no
  Play Services dependency. A Drive REST API (`drive.file`) upgrade path is
  documented below if it is ever needed.
- **Android Auto Backup:** DB and DataStore excluded (Q6, Phase 2).

### Dependencies to add (in the phase that first needs them)

| Phase | Dependency | Why |
|---|---|---|
| 1 | `kotlinx-coroutines-test` (test) | Flow/coroutine tests |
| 2 | Room (`runtime`, `ktx`, `compiler` via **KSP**), KSP plugin | persistence |
| 2 | `datastore-preferences` | currency, last-backup status |
| 2 | `room-testing`, Robolectric *or* instrumented tests | DAO/transaction tests |
| 3 | `lifecycle-viewmodel-compose`, `lifecycle-runtime-compose` | VM + `collectAsStateWithLifecycle` |
| 3 | `navigation-compose` | type-safe routes (uses kotlinx-serialization) |
| 3 | `material-icons-core` (if needed) | M3 no longer pulls icons in transitively |
| 7 | `glance-appwidget`, `glance-material3` | widget |
| 8 | `kotlinx-serialization-json` + serialization plugin (KGP 2.2.10) | backup JSON |

Versions get picked at implementation time, and each must be compatible with
AGP 9 built-in Kotlin 2.2.10. KSP must be a KSP2 release that supports
AGP built-in Kotlin.

### Drive integration: options considered

1. **SAF document picker (chosen).** User picks a location (Drive, local,
   other provider). The file is visible and manageable in Drive. Limits: Drive
   must be installed/signed in on the device. Drive uploads asynchronously
   after the provider accepts the write, so "success" means the provider
   accepted the bytes. A persisted URI permission allows "back up again to
   the same file".
2. **Drive REST API, `drive.file` scope.** Needs a Google Cloud project, the
   Drive API enabled, an OAuth consent screen, Android OAuth clients
   (package + SHA-1 for debug and release keys), and Play Services
   `AuthorizationClient` plus an HTTP client. Benefit: confirmed upload and
   possible future scheduled backups.
3. **`drive.appdata`.** Hidden from the user and wiped if the app is
   uninstalled, which conflicts with "a file the user can find/manage". Rejected.

## Decisions from Phase 0 review (approved 2026-10-26)

- **Q1 — Overspend (option c):** at month close, a category's negative remaining is
  posted as a `FINALIZE_DEBIT` to that category's own surplus pocket. **Balances may go
  negative.** A negative pocket is repaid by later surpluses or by transfers in. Transfers
  and boosts *from* a pocket are refused if they exceed its balance, so a negative pocket
  can't send anything.
- **Q2 — No overall budget:** the overall plan = sum of category plans, flagged
  `overallDerived`. A derived overall never warns and has no unallocated surplus.
- **Q3 — Changes in a closed month:** allowed. `MonthFinalizer.hasChangesSinceClosing`
  detects drift, and closing again posts only per-pocket deltas (`ADJUSTMENT_*`) with
  `revision + 1`. Reopen posts reversing adjustments. It is refused if any pocket would end
  below zero (surplus already moved or reserved). Since Q27 this covers expenses only: budget
  and category changes no longer reach a closed month.
- **Q4 — Boosts:** one boost = one source pocket (category or Unallocated). Allowed for the
  current month and future months that aren't closed. Unspent boost money is part of the
  destination category's remaining, so it becomes that category's surplus at close.
- **Q5 — Currency:** default **EUR**, not the device locale. Once data exists, switching
  is only allowed between currencies with equal fraction digits; amounts are never converted.
- **Q6 — Auto Backup:** exclude the database and DataStore (done in Phase 2).

## Phase 1 — domain layer (done)

Pure Kotlin under `domain/` (`model`, `calculation`, `surplus`). No Android, Room or
coroutines. The persistence layer will commit each `Outcome.Ok` record set in one Room transaction.

- **Rounding:**
  - Weekly → monthly is `(W·N + 3) / 7` in integer minor units, which is half-up. A .5 tie
    can't happen when dividing by 7.
  - The pace guide is rounded half-up too.
  - No intermediate rounding.
- **Overflow:** `Money` arithmetic uses `Math.*Exact` and throws on overflow.
  `AmountParser` caps input at 1e11 minor units.
- **Amount input:** `,` or `.` as the decimal separator. Grouping separators and exponents
  are rejected, and so is precision beyond the currency's digits. Zero is allowed only for
  budget targets (`allowZero`).
- **Zero vs unset:** a target of `0` is a real zero plan; `null` means not configured.
- **Archived categories** leave plans from their `archivedFrom` month. Their expenses still
  appear in summaries.
- **Pace status:** `NO_BUDGET` if effective ≤ 0; `OVER` if remaining < 0; `WATCH` if spent >
  110% of the pace guide; otherwise `ON_TRACK`. Today counts as elapsed.
- **Closing:** the current month may be closed early (later expenses → re-close); future
  months may not. Closure records keep a `MonthSummary` snapshot.
- **Unallocated surplus** = max(0, overall base − Σ category bases). Boosts are excluded
  because they raise both sides equally.
- Spec deviation: a boost's funding is linked to a source **pocket**, not to a specific
  credit entry (`sourceSurplusEntryId` in spec §10). Surplus within a pocket is fungible.
- Tests: 51 domain unit tests (`app/src/test/.../domain/`).

## Phase 2 — local persistence (done)

- **Dependencies added:** Room 2.8.5 (KSP 2.3.12, Room Gradle plugin) and DataStore
  Preferences 1.2.1. 1.3.0 was skipped because it was released only days earlier.
  Test-only: Robolectric 4.17, room-testing, kotlinx-coroutines-test 1.10.2, and
  androidx.test core-ktx 1.7.0.
- **Robolectric** runs Room tests on the JVM (`./gradlew testDebugUnitTest`). Its API 36+
  runtime needs `--add-opens=java.base/jdk.internal.access=ALL-UNNAMED`, which is set in
  `app/build.gradle.kts`.
- **Schema:** version 1, exported to `app/schemas/`; commit it. There is deliberately **no
  destructive-migration fallback**. Future schema changes need an explicit `Migration`
  plus a `MigrationTestHelper` test against the exported JSON.
- **Storage conventions:**
  - money is `Long` minor units
  - months are `YYYY-MM`, dates are ISO `YYYY-MM-DD` (local), instants are epoch millis
  - a null category on surplus rows = the Unallocated pocket
  - Month queries use the half-open ISO date range `[YYYY-MM-01, next-01)`.
- **Budget versions:** unique on `(scopeKey, effectiveFrom)`. `scopeKey` = `@overall` or
  the category id, so the overall budget is covered too (SQLite treats NULLs as distinct).
  Saving the same month updates that version in place.
- **Categories:**
  - Archived via `archivedFrom` month, not a boolean.
  - Every reference is FK `RESTRICT`, except budget configs (`CASCADE`).
  - `deleteIfUnused` deletes only categories with no expenses, ledger, boosts or snapshots.
  - Names are trimmed, 1–40 chars, and not required to be unique.
- **Atomicity:** every surplus operation reads the ledger, plans in the domain layer, and
  writes in one `withTransaction`. Tests cover a forced mid-transfer failure (no partial
  rows) and 5 concurrent closes of the same month (exactly one succeeds).
- **Closures:** one row per (month, revision) plus a normalized per-category snapshot
  table. Only `reopenedAt` is ever updated.
- **Settings (DataStore):** `currency_code` (default EUR) and `last_backup_at`.
  `setCurrency` enforces the Q5 rule. "Has data" = any expense, budget config or
  ledger row.
- **Clock:** `AppContainer` uses a clock that reads the device's *current* zone on every
  call, so "today" stays correct after travel. Tests use a fixed Europe/Riga clock.
- **Auto Backup (Q6):** `data_extraction_rules.xml` (API 31+) and `backup_rules.xml`
  (API 28–30) exclude the `database` domain and `datastore/`. The exclusion also covers
  **device-to-device transfer**, for consistency with "explicit backup only". The
  explicit backup (Phase 8) is the migration path.
- **Not done here:** no starter categories are seeded; the Phase 3 setup flow decides. No
  migration tests exist yet, because there is only schema v1.
- Tests: 21 persistence tests (`app/src/test/.../data/`), plus the 51 domain tests.

## Phase 3 — app shell and overview (done)

- **Dependencies added:**
  - Navigation Compose 2.9.8 with type-safe `@Serializable` routes
  - the Kotlin serialization plugin, pinned to the project Kotlin 2.2.10
  - kotlinx-serialization-core 1.9.0, the Kotlin 2.2 line (Navigation itself asks for
    1.7.3; it resolves to 1.9.0)
  - lifecycle-viewmodel-compose and lifecycle-runtime-compose 2.11.0
  - material-icons-core, version from the BOM (1.7.8)
  - Test-only: Compose ui-test-junit4, plus Espresso 3.7.0. ui-test-junit4 pulls 3.5.0,
    whose input injection fails on API 37 under Robolectric.
- **Navigation:** a bottom bar with Overview, Spending, Budgets, Surplus and Settings. Tabs
  keep and restore their state. The expense editor and the non-overview tabs are
  placeholders until their phases. Tapping a category opens `TransactionsRoute(categoryId)`.
- **Insets:** the outer Scaffold applies and consumes only the bottom bar's padding; each
  screen's own Scaffold/TopAppBar handles the top. Verified edge-to-edge on an API 37 emulator.
- **Overview:**
  - Content: month selector (plus "Go to current month"), remaining/spent card, base
    budget and surplus boosts on separate lines, pace status (icon + text, never colour
    alone) with the pace guide and days left, saved-surplus shortcut, category rows.
  - Categories active in the month are listed even without a budget. Archived categories
    with spending in the month are shown and flagged.
  - Banners: closed month, changed since closing, category plans above overall.
  - Empty states: no categories (offers starter categories), no budget (links to
    Budgets), no spending.
  - Loading and error-with-retry states.
- **Starter categories:** Groceries, Eating out, Transport, Home, Fun, Other. They come from
  string resources, so they're localisable, and are created only when no categories exist.
- **FAB:** uses the content-slot `ExtendedFloatingActionButton` overload. The animated
  `expanded` overload left the label out of the semantics tree, so TalkBack would have read
  only "Button". The FAB is hidden until a category exists.
- **Formatting:** `util/MoneyFormatter` is the single currency formatter (locale-aware,
  currency precision). Month names use the standalone form ("LLLL").
- **Robolectric UI tests** use `@GraphicsMode(NATIVE)`; legacy graphics mis-measures text.
- **Known gap (closed in Phase 4):** the selected month survived tab switches and configuration
  changes but not process death. It now lives in `SavedStateHandle`.
- Tests: 14 new (ViewModel 6, Compose UI 5, formatter 3); 87 unit tests total.
- **Manual check on emulator** (API 37), with budgets/expenses seeded via sqlite:
  - first launch, starter categories, populated overview (totals checked by hand)
  - over-budget row, month navigation, tab switch, dark theme
  - no crashes in the crash log

## Decisions from Phase 4 review (approved 2026-10-27)

- **Q7 — Amount input:** the system decimal keyboard, with the amount field focused on entry.
  No in-app keypad.
- **Q8 — Future dates:** refused. The picker stops at today and `ExpenseDraft.validate` rejects a
  later date. Repository `add`/`update` don't check this: tests and a future restore may need such
  rows.
- **Q9 — Preselected category:** the category of the most recently *added* expense (edits don't
  count), taken from the expense table, so nothing new is stored. A category passed in from a
  category's spending list wins. An archived category is never preselected.
- **Q10 — Spending tab:** one month at a time, with the same month selector as Overview, a total
  for the current filter, category chips and note search.

## Phase 4 — expense logging and history (done)

- **No new dependencies.**
- **Domain:** `domain/expense/ExpenseDraft.validate` reports every problem at once: amount
  (via `AmountParser`), missing category, future date.
- **Editor** (`ui/expenses/ExpenseEditor*`):
  - Amount field (locale symbol as prefix or suffix, locale decimal separator in placeholder and
    prefill), category chips, Today / Yesterday / date-picker chips, optional note.
  - Keyboard Done saves. The common path is FAB → amount → ✓.
  - Before the first save attempt only unfixable amount errors show (too many decimals, too
    large). After it, all errors show and update live.
  - Archived categories are hidden, except the one an old expense already uses.
  - A closed month that the save would change (the new date's or the original's) gets a hint to
    close it again (Q3).
  - Delete asks for confirmation.
- **State deviation:** the editor ViewModel exposes Compose snapshot state, not a `StateFlow`.
  Text-field values must update synchronously, or typing can drop characters and move the
  cursor. The form is mirrored into `SavedStateHandle`.
- **Date picker:** Material's picker uses UTC-midnight millis. Conversion is plain epoch-day
  arithmetic (`util/DateFormatting.kt`), never the device zone, so a picked date can't shift
  day or month. Tested across UTC+14 and UTC−11.
- **Spending** (`ui/expenses/Transactions*`):
  - Grouped by day with day totals (Today / Yesterday / weekday names).
  - Unfiltered, the month total equals Overview's spent; tests check it against `MonthSummary`.
  - Chips: categories active in the month, archived ones with spending in it, and always the
    selected one.
  - Swipe toward the start, or TalkBack's "Delete" custom action, deletes immediately with an Undo
    snackbar (10 s) that calls `ExpenseRepository.restore`.
  - The swipe state uses plain `remember`, not the saveable default. Otherwise an undone row
    would come back in its saved "dismissed" state and delete itself again.
- **Navigation:**
  - Tapping a category on Overview opens `CategorySpendingRoute(categoryId, month)`: a separate
    route with an up arrow and no bottom bar. Spending-tab arguments wouldn't work, because tab
    switches save and restore back stacks and would bring back a stale filter.
  - Close/back use `popBackStack<Route>(inclusive = true)`, so a double tap can't pop the screen
    underneath.
  - Month, category and query filters live in `SavedStateHandle`. Overview's month does too
    (null = follow the current month).
- **Widget:** saving updates Overview reactively. Widget refresh triggers come in Phase 7.
- **Found on the emulator and fixed:**
  - The keyboard stayed open over the date picker, hiding the lower weeks and OK.
  - Opening search didn't focus the field.
  - Both now have regression tests; the date-picker test was confirmed to fail without the fix.
- **Tests:**
  - 47 new (134 total): domain 5, formatting 3, repository 1, editor VM 12, Spending VM 7,
    editor UI 9, Spending UI 8, Overview VM 1, and 1 end-to-end flow.
  - The end-to-end flow runs the real activity, Room and DataStore under Robolectric: add from
    Overview → Overview updates → edit from Spending → delete + undo → last-used preselect + Done
    → drill-down and back. It was stable across 3 reruns.
  - `ui/ViewModelTest` is a shared base (Main dispatcher, temp DataStore). Its `awaitValue` result
    must be bound: as the last expression of `runTest`, T is inferred as `Unit`.
- **Manual check on emulator** (API 37, fresh install):
  - Add with picker (future days disabled); last-used + Done; Overview and Spending totals match
    (€22.70); swipe delete and undo; edit prefill.
  - The form, Overview month and Spending month survive activity and ViewModel destruction
    ("Don't keep activities").
  - Dark theme; no crashes in the crash log.

## Decisions from Phase 5 review (approved 2026-10-27)

- **Q11 — Effective month:** a budget change applies from the month shown in the Budgets tab
  (default: the current month) until a later scheduled change, which stays in force. Past
  and future months can be edited. In a closed month the editor shows the "close it again"
  hint (Q3). *Superseded in part by Q27: a closed month can't be edited.*
- **Q12 — Category management:** lives in the Budgets tab: add, rename, archive and
  unarchive, move up and down, and delete only when the category has no history. *Delete is
  superseded by Q28.*
- **Q13 — Monthly target:** budgets can also take a monthly amount. The plan is the **highest**
  of the configured monthly equivalents (daily × N, weekly × N ÷ 7, monthly), never their sum.

## Phase 5 — budget management (done)

- **No new dependencies.**
- **Schema v2:**
  - First real migration: `MIGRATION_1_2` adds `budget_configs.monthlyTargetMinor` (nullable).
    It is registered in `BudzetsDatabase.build`, still with no destructive fallback.
  - `app/schemas/.../2.json` is committed.
  - `MigrationTest` builds a v1 database from the committed `1.json` and opens it with Room,
    which runs the migration and Room's own schema validation. Columns are also compared
    with `2.json`.
  - Room's `MigrationTestHelper` reads schemas only from instrumentation assets, which
    Robolectric can't see without shipping them in the debug APK.
  - A deliberately broken migration was confirmed to fail the test.
  - Also checked on the emulator: data created by the Phase 4 build plus v1 budget rows
    upgraded to v2 with everything intact.
- **Domain:**
  - `MonthlyPlanRule` handles three targets. `MonthlyPlan.determinedBy` is now a set of
    `TargetKind`, which lists every kind tied for the maximum. It replaces `PlanSource`.
  - `BudgetPlanning` adds three helpers:
    - `nextChangeAfter`
    - `previewWith`: resolves a month as if the draft were saved
    - `parseTargets`: empty = not set, 0 allowed, all empty = no budget from that month
- **Budgets tab:**
  - Month selector, plus a closed-month banner.
  - Overall card shows the plan, targets, "Since …" / "Changes in …", and an explanation
    when the overall is derived (Q2).
  - Warning when category budgets exceed the overall; otherwise the unassigned amount is
    shown (it becomes unallocated surplus).
  - Category rows with a ⋮ menu; an Archived section with Unarchive and Delete.
  - Delete asks for confirmation (its budgets go too) and is refused, with a message, for a
    category with history.
  - Archiving starts from the current month; earlier months keep the category.
- **Budget editor** (`BudgetEditorRoute(categoryId?, month)`):
  - Day, week and month fields; "Applies from … until …".
  - Live preview of each equivalent, with a check mark on the one that sets the plan and the
    "highest, not added" rule shown when more than one target is set.
  - "Clear all" means no budget from this month.
  - Save is disabled until the draft differs from the version in force, so no duplicate
    versions are stored.
  - Live warnings for categories above the overall and for closed months in the range.
  - Uses the same Compose-state + `SavedStateHandle` pattern as the expense editor.
- **Shared code:**
  - `ui/components/Banner` (moved from Overview)
  - `amountInputChars()` (moved from the expense editor)
- **Found on the emulator and fixed:** the rename dialog put the cursor before the existing
  name, so typing produced "LeisureFun". The name now opens fully selected. It has a
  regression test, confirmed to fail without the fix.
- **Also fixed:** a race in Phase 4's `ExpenseFlowTest`, which waited for the editor's Cancel
  button (present while still loading) instead of the form.
- **Tests:**
  - 39 new (173 total): plan rule 1, planning 4, repository 1, migration 1, Budgets VM 7,
    editor VM 9, Budgets UI 8, editor UI 7, and the `BudgetFlowTest` end-to-end flow.
  - `BudgetFlowTest`: overall daily → over-overall category → add category → Overview agrees.
    It was stable across 3 reruns.
- **Manual check on emulator** (API 37):
  - v1 → v2 upgrade with real data
  - Each target type, with the preview maths checked by hand (€12 × 31 = €372,
    €70 × 31 ÷ 7 = €310, €400 wins)
  - A November change shows "Changes in November 2026" in October; September is untouched
  - Add, rename, move, archive, and delete (both allowed and refused)
  - Editor draft and Budgets month survive "Don't keep activities"
  - Dark theme; no crashes
- **Phase 8 note:** the backup must include `monthlyTargetMinor`.

## Decisions from Phase 6 review (approved 2026-10-27)

- **Q14 — Which months can close:** any past month, plus the current month early. Expenses
  added after closing mark it "changed since closing", and closing again posts only the
  difference (Q3). Future months can't be closed.
- **Q15 — Reminder:** Overview (on the current month) shows a card for the most recent
  past month that had a budget and isn't closed, with a count of earlier ones. Months with no
  budget are skipped, since closing them would only turn spending into debits.

## Phase 6 — surplus ledger and month close (done)

- **No new dependencies, no schema change.** The Phase 1–2 domain and repository did the
  accounting; this phase adds the screens plus a few pure helpers.
- **Domain:**
  - `CloseReview` (via `MonthFinalizer.review`): per pocket, what closing should leave
    (`target`), what is already recorded (`recorded`), and the difference (`pending`).
    `MonthFinalizer` now uses the same `closureChanges`, so the review and the actual close
    can't disagree.
  - `SurplusLedger.breakdown`: per pocket, from closing / moved / reserved for boosts, summing
    to the available balance (spec §7.5's "available vs transferred vs allocated").
  - `ClosingSchedule.unclosedBudgetedPastMonths` drives the Q15 reminder.
  - `MonthFinalizer.REOPEN_NOTE` marks reopen entries so history can tell them from re-closes.
- **Repository:** `SurplusRepository.observeCloseState(month)` gives the live review plus the
  latest closure record.
- **Month review** (`MonthCloseRoute`):
  - One line per pocket with budget, boost and spent. Spending in a category without a budget
    is stated as "recorded as a debit", the point promised for this phase.
  - Unallocated line, net total, and a "not a bank balance" note.
  - Open → "Close month". Changed → shows only the differences and "Close again". Closed →
    "Reopen month" after a confirmation.
  - A refused reopen names each pocket and the negative balance it would be left with.
  - Notes for an early close of the current month and for a month with no budget.
- **Overview:** the Q15 reminder. Closed and changed banners now carry an action (View,
  Review & close); a past open month gets a "not closed yet" prompt; the current open month
  has a quiet "Review & close this month" link.
- **Surplus tab:**
  - Total, then pockets in category order with Unallocated last. Each shows its breakdown;
    a negative pocket shows "−€x debit" plus how it's repaid.
  - Active boosts with Release (not for closed months).
  - History newest first, filterable by pocket. Closing entries name their source month,
    transfers the other pocket, boosts the boosted category and month.
- **Move surplus / Boost a budget:**
  - Pocket chips showing balances, an "All (€x)" shortcut, live "Only €x is available", and an
    optional note.
  - Boost months start at the current month; a closed month is refused with a banner. A
    preview shows "Budget for X in Month: before + boost = after".
  - Defaults: the passed-in or only pocket with surplus; for a boost, the destination's own
    pocket.
  - Same Compose-state + `SavedStateHandle` pattern as the other editors.
- **Shared:** `ui/components/FormParts` (`FormSection`, `amountErrorText`), replacing three
  copies; `Banner` gained an optional action.
- **Found on the emulator and fixed:**
  - The reopen-refused message lost its line breaks: literal newlines in a string resource
    collapse to spaces, so it now uses `\n`.
  - Negative amounts used a hyphen.
  - The boost preview's "Groceries’s budget" was rephrased.
- **Tests:**
  - 28 new (201 total): domain 3, repository 1, month review VM 4, surplus VM 4, move/boost
    VM 6, overview VM 1, review UI 4, surplus/boost/move/reminder UI 4, and `SurplusFlowTest`.
  - `SurplusFlowTest`: set budgets → close this month early from Overview → move → boost next
    month → Overview shows the boost → a late expense → close again. It was stable across 3
    reruns, as were the other two flows.
- **Manual check on emulator** (API 37):
  - September budget and expenses set up through the UI → Overview reminder → review (+€50
    Groceries, −€40 debit for unbudgeted Eating out, +€400 unallocated, net +€410) → close.
  - Surplus breakdowns; move €40 to repay the debit; boost November €30
    (preview €200 + €30 = €230).
  - Reopen refused, listing the pockets; release boost; refused again for Unallocated only.
  - Move form survives "Don't keep activities"; dark theme; no crashes.

## Decisions from Phase 7 review (approved 2026-10-27)

- **Q16 — What the widget shows** beyond the spec's minimum (month, spent, effective budget,
  remaining, bar): pace status in words with days left, the category furthest over budget, and
  saved surplus. The extras only appear at sizes with room for them.
- **Q17 — Quick add:** a "+" button on the widget opens the app straight at Add expense.

## Phase 7 — home-screen widget (done)

- **Glance 1.2.0** (`glance-appwidget`, plus `glance-appwidget-testing` for tests). The widget
  is written in the same Compose style as the app, instead of hand-built `RemoteViews`.
  `GlanceTheme` gives dynamic colours and dark mode. No schema change.
- **Layouts** (`SizeMode.Responsive`, default 3×2, resizable):
  *`SizeMode.Exact` since "Fitting widget text" (2026-11-08); the sizes below are where lines are
  added.*
  - Small (2×1): remaining (or "spent" with no budget) and the bar.
  - Medium: adds the month, the "+" button, "€x of €y spent", and status · days left (icon and
    words, never colour alone).
  - Large (4×2 and up): adds the most over-budget category and saved surplus.
- **Same source of truth:** `WidgetStates.observe` combines the repositories' flows (month
  summary, categories, surplus balances, currency) into a `WidgetState`. `WidgetStates.build`
  does the mapping and is tested on its own.
  - Only categories with a budget or a boost count as "over". With no budget, spending is
    shown as plain spending: a full bar in the normal colour, not red (`isOver`).
- **Refresh triggers:**
  - `WidgetRefresher` watches Room's invalidation tracker for every table the widget reads,
    plus the currency in DataStore, debounced 500 ms. Every write the app makes goes through
    Room, so expenses, budgets, categories, transfers, boosts, closes and the Phase 8 restore
    are all covered without hooks in each screen. It runs only while a widget exists: started
    on app launch if one does, and from `onUpdate` when the first one is added.
  - `WidgetSchedule`: one inexact, non-waking alarm just after local midnight, so days left and
    the month roll over. Rescheduled on every refresh.
  - The daily `updatePeriodMillis` and the update Android sends after a reboot are fallbacks.
    *`updatePeriodMillis` is 0 since "Widget pace and power".*
- **Missing data:** no categories → "Open Budzets to set up categories and a budget."; no
  budget → spending only, "No budget set".
- **Quick add:** the widget opens `MainActivity` with `ACTION_ADD_EXPENSE`. The activity is
  `singleTop`, so a running app gets `onNewIntent` and Add expense opens on top of where it was
  (an editor already open is kept). A recreated activity doesn't replay the request.
- **Found on the emulator and fixed:**
  - The widget didn't change after an expense was added while its Glance session was still
    alive. `provideGlance` loaded one snapshot before `provideContent`, and an update to a live
    session only recomposes it, so it showed the old snapshot. The content now collects
    `WidgetStates.observe` inside `provideContent`. The first value is loaded up front so the
    first frame has data.
  - With no budget, any spending showed a full red bar, as if over budget.
- **Known limits:**
  - "Today" is fixed for a session. A session alive at midnight shows yesterday until the next
    change; sessions last seconds, so this is rare.
  - Q18 below: after an app update, the launcher icon can reopen Add expense.
- **Tests:**
  - 14 new (215 total): state mapping and midnight schedule 5, content at each size 5,
    refresher 1, live state flow 1, quick add 2.
  - `WidgetStateFlowTest` keeps one collection open, as a session does. Setup, an expense, a
    budget and a currency change must each arrive through it.
- **Manual check on emulator** (API 37, widget at 4×2):
  - Quick add from the widget → €12.50 → home shows it; a second quick add within seconds →
    €19.50 (the bug above).
  - Edit €7 → €27 (€39.50), delete (€12.50) and a €10 Groceries budget ("Over by €2.50",
    "Groceries over by €2.50") all reached the widget.
  - Light and dark theme. Small and medium sizes are covered by the content tests, not
    resized by hand.

## Decisions from Phase 8 review (approved 2026-10-28)

- **Q19 — Settings:** the full §7.6 screen, not only backup: backup and restore, last-backup
  status, a currency picker (the Q5 equal-decimals rule), how budgets work, privacy, and
  versions.
- **Q20 — Backup destination:** a new dated file each time (`budzets-backup-YYYY-MM-DD.json`,
  and the picker adds " (1)" if the name is taken). Earlier backups are never overwritten.
- **Q21 — Restore safety:** a confirmation stating that data is replaced, plus an automatic
  private copy of the current data, with "Undo restore" until the next restore.
- **Q22 — Fallback:** the save picker alone. It already offers the phone's own storage, and
  restore reads from there too. No separate Share action.

## Phase 8 — backup and restore (done)

- **Dependency:** `kotlinx-serialization-json` 1.9.0, the same version as the
  `kotlinx-serialization-core` already used by navigation, and compatible with Kotlin 2.2.10.
  No schema change; the new `BackupDao` only adds queries.
- **Drive route:** the Storage Access Framework, as chosen in Phase 0, with no Google sign-in
  and no Cloud project. Drive appears in the system picker when its app is installed and
  signed in. A successful write means Drive accepted the file; it uploads it afterwards.
- **File format** (`data/backup/BackupFormat.kt`, version 1): a JSON envelope with `format`,
  `schemaVersion` (the format's own version, not the database's), `appVersion`, `createdAt`,
  `checksum` and `data`. `data` holds the settings (currency), categories, budget versions,
  expenses, the ledger, boosts, and month closures with their category snapshots.
  - Instants are ISO-8601; other values follow the database conventions. Pretty-printed, so the
    file can be read by hand.
  - Rows are in insertion order, so ties in "newest first" lists survive a restore.
  - The checksum is SHA-256 of `data` in compact form, so re-indenting is fine but any changed
    value is caught.
  - Never stored: the last-backup time, the restore marker, and any credential or device id.
- **Reading a file** (`BackupCodec.decode`, `BackupValidator`): nothing is touched until it
  passes every check.
  - Not JSON, or no format marker → "not a backup". A file cut short is "damaged".
  - A newer `schemaVersion` → "update the app". Version 0 or a missing version → damaged.
  - Checksum mismatch, missing or unknown fields → damaged.
  - Content checks: unique ids and keys; every reference resolves; dates, months and instants
    parse; amounts are within the domain's limits (positive ledger and boost amounts, expenses
    up to `AmountParser.MAX_MINOR`); enum values are known; the currency exists.
  - Files over 64 MB are refused.
  - Older formats: only version 1 exists. The decoder has a marked place where a later version
    upgrades an older `data` before decoding. Optional fields missing from a file read as null.
- **Restore** (`BackupRepository`):
  - Export the current data to `noBackupFilesDir/pre-restore-backup.json` (an atomic write,
    never uploaded by Android).
  - Then, in one Room transaction, clear every table (children first) and insert the backup
    (parents first). Any failure rolls back; a failure writing the safety copy stops before
    anything changes.
  - Then set the backup's currency, bypassing the equal-decimals rule since all amounts were
    replaced, and record the restore time, which turns on Undo.
  - Undo restores the safety copy the same way, then deletes it and clears the marker.
  - Known limit: the currency lives in DataStore, outside the Room transaction. If that one
    write failed after the data was committed, the old currency would remain.
- **Screens and widget** update through the existing flows and Room invalidation; the widget
  needed no hook (checked in `WidgetRefresherTest`). Open editors in other tabs whose record is
  gone after a restore show their existing "not found" state.
- **Settings screen** (`ui/settings`):
  - The backup card: what backup does, the last backup time (on this phone), "Back up now" and
    "Restore", and a progress line while busy.
  - After a restore, a banner with "Undo restore", which asks first.
  - The restore confirmation shows the backup's date, its counts (categories, expenses, closed
    months), the expense date range and currency, and the replacement warning.
  - Currency: a searchable list of currencies in use today, without historic ones.
    Different-decimals currencies are disabled with "N decimals" once amounts exist.
  - Static sections: how budgets work, privacy, versions.
  - Messages for every outcome: saved, not confirmed, failed, not a backup, too new, damaged,
    too large, unreadable, restored, restore failed, undone, undo failed, currency refused.
  - The chosen file is held in memory only. After process death it is picked again, since the
    file permission ends with the activity anyway.
- **Not done here:** the Overview shortcut to backup status (spec §7.1). It is left for Phase 9.
- **Tests:**
  - 28 new (243 total): codec 10, repository 5, Settings VM 6, Settings UI 7. The widget
    refresher test now covers a restore.
  - `BackupRepositoryTest` restores a full data set into a second, empty database and compares
    a fresh export plus month summaries, balances, boosts, closed months, categories and the
    last-added category. The data set covers every kind of record, including a reopened and
    re-closed month, a re-close adjustment, a released boost and an archived category.
  - Other repository tests: a mid-way failure leaves the data as it was; restoring a JPY backup
    over EUR data; an empty install round trip.
  - Lint: 0 errors; the one new warning (a plural) was fixed.
- **Manual check on emulator** (API 37, through the real system picker, saving to Downloads):
  - Back up: the suggested name; "Backup saved"; the file is readable JSON; a second backup
    became "… (1).json".
  - Add an expense → restore → it is gone, and the widget updates → undo → it is back.
  - A hand-edited file → damaged; a non-backup → "isn't a Budzets backup"; a file cut short →
    damaged. Data unchanged each time.
  - Currency picker: JPY disabled ("0 decimals"), USD chosen.
  - Close October + €5 November boost + USD → back up → `pm clear` → restore. Overview,
    Surplus and the widget show the same values as before, in USD.
  - **Not checked:** Google Drive itself. The emulator has no Google account. Check on a real
    phone: back up to Drive, then restore from Drive.

## Decisions from Phase 9 review (approved 2026-10-28)

- **Q18 — Quick add as the task's root:** fix it (see below).
- **Q23 — Android's own backup:** Google cloud backup stays off, but device-to-device transfer
  (setting up a new phone from the old one) carries the database and settings. This revises Q6
  for the transfer case only.
- **Q24 — Release signing:** from a git-ignored `keystore.properties`; without it the release
  build is unsigned.
- **Q25 — Backup status on Overview** (spec §7.1): a reminder card when there is data and no
  backup, or none in 30 days. "Back up" opens Settings.

## Phase 9 — polish and release readiness (done)

- **Q18 fixed:**
  - The widget's "+" now opens `QuickAddActivity`: invisible, `noHistory`, kept out of recents,
    with its own task affinity. It starts `MainActivity` the way the launcher does (MAIN/LAUNCHER,
    `NEW_TASK | RESET_TASK_IF_NEEDED`), then sends `ACTION_ADD_EXPENSE`, which the singleTop
    activity receives in `onNewIntent`.
  - The app's task therefore always starts from a normal launch, so after an update the icon
    opens Overview.
  - Reproduced first (update → icon → Add expense), then checked on the emulator: with the app
    running, "+" opens Add expense on top of the current tab and Back returns there; after an
    update the icon opens Overview; the relay never shows in recents.
  - Found on the way: after **Force stop**, the widget's buttons do nothing until the widget is
    redrawn. Android cancels a force-stopped app's PendingIntents, and opening the app redraws
    the widget. This is platform behaviour, listed in the README.
- **Q25:** `BackupReminder.due` (in `OverviewViewModel`) gives the rule; the banner shows on the
  current month only.
- **Q23:**
  - `data_extraction_rules.xml` (API 31+) excludes every domain from cloud backup and allows
    device transfer except WorkManager's database, whose jobs belong to the old phone's widgets.
  - `backup_rules.xml` (API 28–30) includes the same files with
    `requireFlags="deviceToDeviceTransfer"`, so cloud backups there are empty too.
  - "Undo restore" is now shown only while the safety copy exists (`BackupRepository.lastRestoreAt`):
    the restore marker travels with the settings, the private copy doesn't.
  - Checked with `bmgr` and the local transport: a device-transfer backup restored all data into
    a cleared app, with no Undo banner; a cloud-style backup restored nothing.
  - Side effect on the emulator: the widget instance disappeared during these `bmgr` restores and
    was re-added. Neither `pm clear` nor a density change removes it. The likely cause is
    Android's widget-restore pruning when restoring onto the same device without the launcher's
    data (not chased further).
- **Q24:** `signingConfigs.release` reads `keystore.properties` (storeFile, storePassword,
  keyAlias, keyPassword). `.gitignore` covers it plus `*.jks` and `*.keystore`. The README explains
  how to create a keystore.
- **Release build — found and fixed:**
  - The widget never rendered: it stayed on Glance's loading spinner.
  - Glance pulls in WorkManager 2.7.1, whose consumer rule is `-keep class * extends InputMerger`.
    In R8's full mode that keeps the class but not its constructor, so WorkManager couldn't
    instantiate `OverwritingInputMerger` and Glance's session worker never ran.
  - Fix: `app/src/main/keepRules/workmanager.keep` keeps the constructors.
  - Smoke-tested a signed release on the emulator (throwaway keystore): restore from a file,
    every tab, the expense editor, backup (its file keeps real field names), the widget rendering
    and refreshing, and quick add. No crashes. The release APK is 6.5 MB, the debug one 38 MB.
- **Large fonts and screen sizes:**
  - At font scale 2.0 the five bottom-bar labels broke mid-word. From 1.5 the bar now shows icons
    only, each named for screen readers; below that, labels stay on one line.
  - Every tab was checked at 2.0, and Overview at about 308dp wide; text wraps, nothing is
    clipped.
  - Light and dark themes had been checked in earlier phases and with the widget.
- **Accessibility audit:** every icon button has a description. The icons without one are
  decorative, sitting next to text that says the same thing.
- **Privacy review:**
  - No INTERNET permission. All requested permissions are normal ones from WorkManager:
    WAKE_LOCK, ACCESS_NETWORK_STATE, RECEIVE_BOOT_COMPLETED, FOREGROUND_SERVICE.
  - Exported components are the launcher activity, the widget receiver, and library components
    guarded by system permissions.
  - No logging in app code.
- **Clean-ups:** removed the unused `glance-material3` (offered in Phase 7), the template colours
  and a redundant activity label (lint). Lint: 0 errors. All 10 remaining warnings say a newer
  Gradle, AGP or library version exists. Upgrading is left as its own deliberate step, since the
  library versions must stay compatible with built-in Kotlin 2.2.10.
- **Spec kept in step:** `PROJECT_PLAN.md` gained "(Phase 8/9 review: …)" notes where decisions
  refined it (§4 Drive, §6.8, §7.1, §7.6, §14).
- **README.md:** building, release signing, architecture, data/backup/privacy, migrations and
  recovery, known limitations.
  - The recovery recipe copies the database with its `-wal` and `-shm` files. Checked on the
    emulator: the main file alone was 4 KB, with all the data still in the WAL.
- **Tests:**
  - 248 total, 5 new: the quick-add relay, the backup reminder rule and both of its banners, and
    Undo hidden without the safety copy.
  - Fixed two flaky tests, each confirmed before fixing:
    - `SurplusFlowTest`: the new reminder banner moved "Review & close" under the floating
      Add expense button, which took the tap. That step now clicks through the accessibility
      action.
    - `SettingsViewModelTest`: in about half of full-suite runs the state stayed stale. Logging
      showed the stored currency was right while the ViewModel's state never updated. Without a
      subscriber between awaits, `WhileSubscribed` stops on the virtual clock, and the restart
      sometimes never reached the test scheduler. The tests now keep a collector in
      `backgroundScope`.
  - Five full runs in a row were clean. Instrumented tests (the template test) pass on the
    emulator.
- **Not verified here:** Google Drive itself (the emulator has no Google account); see Phase 8.

## Dependency upgrades (2026-10-28)

The upgrades lint flagged, limited to versions released at least two weeks earlier. Release dates
were read from the Maven repositories (the POMs' Last-Modified) and Gradle's release list.

| What | From | To | Released |
|---|---|---|---|
| Gradle wrapper | 9.6.0 | 9.8.1 (with SHA-256) | 2026-10-07 |
| Kotlin (compiler, Compose and serialization plugins) | 2.2.10 | 2.4.21 | 2026-10-08 |
| kotlinx-serialization (core, json) | 1.9.0 | 1.11.0 | 2026-04-09 |
| kotlinx-coroutines | 1.9.0 (app, transitive) / 1.10.2 (tests) | 1.11.0 both | 2026-05-07 |
| Compose BOM | 2026.02.01 | 2026.09.00 (Compose 1.12.1, Material 3 1.4.0) | 2026-09-09 |
| Navigation Compose | 2.9.8 | 2.10.2 | 2026-09-23 |

- **Held back as too new** (lint still lists them; take them from about 2026-11-04):
  - Gradle 9.8.2 (2026-10-19)
  - AGP 9.5.0 (2026-10-28)
  - DataStore 1.3.0 (2026-10-21)
  - kotlinx-serialization 1.12.0 (2026-10-19)
- **Kotlin under AGP 9:**
  - AGP 9.4.1 bundles KGP 2.2.10. The `kotlin` catalog version drives the Compose and
    serialization plugins, and Gradle resolves KGP to the higher version: `buildEnvironment`
    shows `kotlin-gradle-plugin:2.2.10 -> 2.4.21`.
  - KSP 2.3.12 (KSP2, independent of the Kotlin version) still generates Room's code.
  - The compiler gave no new warnings.
- **Coroutines were misaligned:** the app shipped 1.9.0 (from other libraries) while tests ran
  1.10.2. The app now declares `kotlinx-coroutines-android` at the catalog version, so both use
  1.11.0.
- **Not upgraded:** WorkManager stays at Glance's 2.7.1. It isn't declared and lint didn't flag
  it; the keep rule from Phase 9 covers it.
- **Verification:**
  - Each step (Gradle; Kotlin with serialization and coroutines; Compose and Navigation) was
    built and passed the full suite before the next. Then two more full runs: 248 tests, no
    failures.
  - Lint: 0 errors; the 5 warnings are the held-back versions.
  - Instrumented test passes.
  - Signed release smoke test on the emulator: restore from a file, every tab, the expense
    editor (navigation arguments), the boost form, backup, the currency picker, the widget
    rendering and refreshing, and quick add. No crashes. Release APK 6.6 MB.

## Performance pass (2026-10-28)

The user found start-up laggy on a **debug build run from Android Studio**: a long wait before
Overview, a spinner before the numbers, and stutter in the first seconds. Much of that comes
from the debug build itself: no R8 and no compiled code. Against the same data, debug took 2.3×
as long as release to show Overview (554 ms against 236 ms, below). The review still found
start-up costs that apply to both builds.

- **Findings:**
  1. No Baseline Profile for the app's own code. The release APK only carried the libraries'
     profiles.
  2. `BudzetsApplication.onCreate` asked AppWidgetManager for widgets (a binder call) on the main
     thread. With a widget, it then built the database and DataStore there, before the first frame.
  3. WorkManager 2.7.1 (brought by Glance, used only by the widget) initialized on every cold
     start through androidx-startup, on the main thread.
  4. The widget refreshed 500 ms after every app start, so a Glance session, WorkManager work and
     database reads competed with the first frames on slow devices.
  5. Overview subscribed to about 15 Room queries. Six were duplicates:
     `observeHasChangesSinceClosing` re-subscribed the month summary (4 queries), the ledger and
     the closed months. StateFlow drops equal states, so this wasn't a second recomposition per
     write. It was doubled queries and recomputation, and for a moment the close status could lag
     the new figures.
  6. All 10 screens showed a spinner the moment they were loading, even when data came a frame or
     two later.
- **Changes:**
  - New `:baselineprofile` module (`com.android.test` + `androidx.baselineprofile`):
    - `BaselineProfileGenerator` covers cold start, starter categories on a fresh install, an
      Overview scroll, every tab, and Add expense.
    - `StartupBenchmark` measures cold start without and with the profile.
    - The generated `baseline-prof.txt` and `startup-prof.txt` (2,113 of their rules are app code)
      are committed under `app/src/release/generated/baselineProfiles/`.
    - The app declares `profileinstaller`.
    - The plugin adds the `benchmarkRelease` and `nonMinifiedRelease` build types. Both are
      signed with the debug key when `keystore.properties` is absent, and the existing keep rules
      cover them.
  - `BudzetsApplication`: the widget check and `widgetRefresher.start()` now run on `appScope`.
    The container's `by lazy` properties are synchronized, so Overview's first access is safe.
  - WorkManager starts on demand:
    - `BudzetsApplication` is a `Configuration.Provider`.
    - The manifest removes `WorkManagerInitializer` from the startup provider. EmojiCompat,
      ProcessLifecycle and ProfileInstaller still run there.
    - `work-runtime` is declared at the 2.7.1 Glance already brought, only to compile against
      `Configuration.Provider`; nothing is upgraded.
  - `WidgetRefresher` no longer refreshes on Room's initial emission (`emitInitialState = false`).
    A one-shot timer refreshes 3 s after start instead
    (`STARTUP_REFRESH_DELAY_MILLIS`, a constructor parameter so tests can shorten it). Writes still
    refresh after the 500 ms debounce. The start-up refresh is kept because it re-arms a midnight
    alarm lost to a force-stop.
  - Overview subscribes once each to the summary, ledger, closed months, categories, configs and
    settings: about 9 queries. Close status and the surplus total come from the same ledger and
    summary, through a new pure `SurplusRepository.hasChangesSinceClosing(ledger, summary)`. It
    replaces `observeHasChangesSinceClosing`, which only Overview used.
  - `ui/components/LoadingIndicator`: the spinner appears only after 400 ms. All 10 screens use it.
  - Overview calls `ReportDrawnWhen { state !is Loading }`, so start-up measurements (and Android's
    "Fully drawn" log) can see when the numbers are on screen.
- **Versions** (all at least two weeks old; the POMs' Last-Modified on maven.google.com):

  | What | Version | Released |
  |---|---|---|
  | Benchmark: `androidx.baselineprofile` plugin, `benchmark-macro-junit4` | 1.5.0 (works with AGP 9.5.0) | 2026-09-09 |
  | UiAutomator | 2.4.0 | 2026-07-01 |
  | ProfileInstaller | 1.4.1 (was 1.4.0, transitive) | 2024-10-02 |
  | WorkManager `work-runtime` | 2.7.1 (unchanged, now declared) | 2021-11-17 |

- **How it was measured:**
  - AVD `Medium_Phone_API_37.0` on an Apple M2, started with `-gpu host`. The AVD's default
    `-no-window` renderer is SwiftShader (software), which made every frame look slow; those
    first numbers were discarded.
  - Seeded data: 6 starter categories with budgets from May, an overall budget, and 713 expenses
    over May to October. The widget was on the home screen.
  - First frame is `am start -W` TotalTime. Content is the "Fully drawn" time from `ReportDrawnWhen`.
    The "before" builds are the previous commit plus only that marker.
  - Before and after were installed alternately, 3 rounds of 10 cold starts each. Runs taken an
    hour apart drifted by ±20 ms, more than the effects measured, so only interleaved runs are
    compared.
  - Release APKs were compiled with their profiles (`speed-profile`), as after background
    compilation or a Play install.

  | Build | First frame, before → after | Overview content, before → after |
  |---|---|---|
  | Debug | 342 → 319 ms | 569 → 554 ms |
  | Release | 209 → 202 ms | 237 → 236 ms |

  Macrobenchmark (`StartupBenchmark` on `benchmarkRelease`, 10 cold starts each). This measures
  the profile against an uncompiled install, which is how a sideloaded APK starts:

  | | No profile | Baseline Profile |
  |---|---|---|
  | Time to initial display | 229.7 ms | 228.3 ms |
  | Time to full display (Overview content) | 502.6 ms | 459.4 ms |
  | Frame CPU time P50 / P90 / P99 | 11.6 / 18.6 / 108.7 ms | 3.4 / 17.8 / 83.6 ms |

- **Reading the numbers:**
  - On this fast emulator the code changes save tens of milliseconds, and the app's profile adds
    little on top of the libraries'. Both matter more on a slow phone, where the widget refresh
    and WorkManager start used to overlap the first second.
  - The clearest effect is the profile cutting per-frame CPU time in the first seconds by about
    3×. That is the early stutter.
  - Spinner: screenshots taken during a debug cold start showed the old build's loading frame
    with a spinner, and the new one with only the top bar and navigation bar until the numbers
    arrived.
  - `gfxinfo` janky-frame percentages for a scroll and tab tour right after launch were the same
    before and after (debug about 5%, release about 2–3%).
- **Found while benchmarking:**
  - With a widget, a kill during the widget's Glance session leaves a WorkManager job.
    JobScheduler then restarts the process (`bound-service SystemJobService`), which broke the
    benchmark's cold-start precondition. `StartupBenchmark` now calls `killProcess()` at the end
    of `setupBlock`.
  - On a phone this is ordinary WorkManager behaviour. It also explains why, in the manual check,
    the widget was already current 2.4 s after a restart that followed a force-stop: the
    interrupted session ran again. The 3 s start-up delay itself is covered by the new
    `WidgetRefresherTest` case.
- **Deviations from the plan:**
  - No test that "one write produces a single Ready state". StateFlow conflation makes that
    unobservable, so the existing Overview tests cover the behaviour.
  - `ReportDrawnWhen` and the benchmark's `killProcess()` were added along the way.
  - README: AGP version corrected to 9.5.0 (commit `10c16f0`).
- Release APK: 6.69 → 6.87 MB. The startup profile makes R8 lay out the dex for start-up.
- **Verification:**
  - 249 unit tests (one new), 3 full runs, no failures.
  - Lint: 0 errors. The 2 warnings are Gradle 9.8.2 and `work-runtime` 2.12.0 being available.
  - Instrumented test passes.
  - Profile generated and both benchmarks pass on the emulator.
  - Manual checks on the R8 release build: quick add from the widget on a cold start opens Add
    expense, and a saved expense showed on the widget within about 1.3 s, so WorkManager's
    on-demand start works under R8. With the debug build, a change made while the app was stopped
    reached the widget after start.

## Performance pass 2: runtime and power (2026-10-29)

The first pass was about start-up. This one asked how the app behaves while it is used and
what it costs in battery, and fixed what was cheap to fix.

- **Already fine (no change):**
  - Nothing polls, and there are no timers or infinite animations. The midnight alarm is `RTC`,
    which doesn't wake the device. The widget's `updatePeriodMillis` is a daily fallback.
    *Corrected later: that period is a wakeup alarm, so it's now 0 (see "Widget pace and power").*
  - Every screen collects with `collectAsStateWithLifecycle` and `WhileSubscribed(5_000)`, so
    hidden tabs and a backgrounded app stop their queries after 5 s.
  - Text fields keep their text in Compose state, so typing never waits for a flow.
  - Lists are lazy and keyed, and formatters are remembered.
  - Month spending is summed in SQL over the `expenseDate` index.
  - Dark theme and dynamic colour are supported.
  - The widget refreshes only after writes (500 ms debounce), once 3 s after start and at
    midnight. Each refresh with no live session runs one Glance session. Glance 1.2's
    `SessionWorker` keeps that WorkManager job alive for 45 s after the first composition, or 5 s
    once the device is idle.
- **Findings:**
  1. R8 optimized only the libraries. `packageScope = setOf("androidx.**", "kotlin.**",
     "kotlinx.**")` came with the project template. The app's own classes (1,419 of 6,114 in the
     release dex) were kept unrenamed and unoptimized:
     - every Compose lambda was a class of its own
     - the Compose compiler's `sourceInformation*` and trace-check calls, which Compose's rules
       remove only from code in scope, still ran on every recomposition
  2. Backup and restore did the JSON work on the main thread. `BackupCodec.encode` (serialize,
     pretty print, a compact copy for the checksum, SHA-256) and `BackupCodec.decode` ran on
     `viewModelScope`'s dispatcher. Only the Room reads were off it.
  3. All screen state was built on the main thread. Room runs queries on its own threads, but
     `map`/`combine` run where the flow is collected, which is `viewModelScope`. That covers
     entity mapping, budget resolution, summaries, ledger sums, close status, the unclosed-months
     scan and the list building. After Save in Add expense, this work for Overview and Spending
     landed on the main thread during the transition back.
  4. Repeated emissions:
     - Every DataStore edit re-emitted every setting. Recording a backup re-emitted the
       currency, and `WidgetRefresher` (which watches `currency.drop(1)`) refreshed the widget
       for nothing, one 45 s Glance job.
     - `hasMonetaryData` re-emitted `true` on every expense, budget or ledger write. Overview
       and Settings then rebuilt their state a second time.
  5. The Spending list (day headers mixed with expense rows) and the Surplus history had no
     `contentType`, so Compose couldn't reuse rows by kind while scrolling.
- **Changes:**
  - `app/build.gradle.kts`: `packageScope` removed, so R8 optimizes everything (the default
    `"**"`). No new keep rules were needed:
    - kotlinx-serialization's rules keep the route serializers that `hasRoute(KClass)` looks up
    - Room's rules keep `BudzetsDatabase_Impl`
    - manifest components are kept by name
    - the committed Baseline Profile is in source names, and R8 rewrites it

    Only 7 app classes keep their names: the Application, the two activities, the two receivers,
    and the database class with its `_Impl`.
  - `BackupRepository.export`, `undoRestore` and `SettingsViewModel.openBackup` encode and
    decode on `Dispatchers.Default`.
  - The six screen `uiState` chains (Overview, Spending, Budgets, Surplus, Month close,
    Settings) end with `.flowOn(Dispatchers.Default)` before `stateIn`, so only the finished
    state reaches the main thread. The editors' small `collect { reference = it }` blocks are
    unchanged; they write Compose state.
  - `SettingsRepository.currency`, `lastBackupAt`, `lastRestoreAt` and
    `ExpenseRepository.hasMonetaryData` drop repeats (`distinctUntilChanged`). New
    `WidgetRefresherTest` case: backup and restore markers don't refresh the widget, and a
    currency change still does.
  - `contentType` on Spending's day headers and expense rows, and on Surplus history rows.
- **Considered, not done:**
  - A composite `(expenseDate, createdAt)` index would avoid a small sort, but it needs a
    migration, and a month is a few hundred rows at most.
  - Skipping widget refreshes whose content didn't change would need the widget state computed
    in the refresher, plus midnight handling.
  - The start-up refresh runs one 45 s Glance session per cold start, also when the process was
    started for the midnight alarm or the daily update; the second update then only recomposes
    the live session. It could be skipped while the midnight alarm is still armed. That is a
    behaviour change, left for the user to decide.
  - `dayName()` builds a formatter per day header. The cost is negligible.
- **How it was measured:**
  - AVD `Medium_Phone_API_37.0` on an Apple M2 with `-gpu host`. `benchmarkRelease` APKs (R8,
    debug-signed, so they install over each other and keep data and the widget) were compiled
    with their profile (profileinstaller broadcast, then `compile -m speed-profile -f`).
  - Seed: 6 categories, budgets from May, 713 expenses over May to October 2026. The backup test
    used 5,000 expenses from May 2023 (a 1.9 MB file). The widget was on the home screen.
  - Builds were installed alternately. Some runs also included "R8 only" and "code changes only"
    builds.
  - Scripts drove the app with `adb shell input`. Per-thread CPU came from `/proc/<pid>/task/*/stat`,
    frames from `dumpsys gfxinfo`, and widget jobs from the `dumpsys jobscheduler` history.
- **Results:**

  | What | Before | After |
  |---|---|---|
  | Release APK | 6.78 MB | 4.84 MB |
  | Dex | 5.65 MB, 6,114 classes (1,419 app) | 3.71 MB, 4,273 classes |
  | Backup of 1.9 MB: slowest frame | 48–200 ms (150 ms typical on the first backup) | 19–65 ms (20 ms typical) |
  | Backup: slow UI-thread frames | 1–3 per backup | 0 |
  | Backup: time until the file is written | 230–380 ms | 230–320 ms |
  | Widget jobs started by one backup | 1 (a 45 s Glance session) | 0 |

  - **Cold start** (`am start -W`, 3 rounds of 10): median first frame 121 → 106 ms, content
    155 → 148 ms. The drift between rounds was larger than that difference, and per round it
    went both ways, so there is no measurable change on this emulator.
  - **Frames and CPU while in use:** no measurable change.
    - Add, save, back: 5.2% vs 5.5% janky frames (6 runs each). Main-thread CPU for 10 saves:
      0.91 s vs 0.97 s, with ±15% between runs.
    - The Spending scroll and the tab tour were within noise.
  - **Where the CPU goes, per saved expense (about 23–25 ms):**
    - about 60% RenderThread (transitions, keyboard, ripples)
    - about 35% main thread
    - about 1% (2 ms) for the app's own data work: Room, all flow computation and the widget

    That small last share is why moving the screen state off the main thread can't show on this
    hardware. No JIT thread ran in either build, so the R8-rewritten Baseline Profile still
    covers the hot code (43,089 profile lines, against 47,454 before R8 merged classes).
  - **Idle:** 0–10 ms of CPU per minute on Overview in the foreground, 20–30 ms per minute in the
    background. No tab draws a frame at rest.
  - **Battery stats for a scripted session** (cold start, two tab tours, a scroll, three
    expenses): app CPU 4.14 s → 3.92 s. One widget job in each session, the start-up refresh.
    Writes during a live session only recompose it.
- **Also found, not changed (left for the user):**
  - Navigation Compose 2.10 crossfades every screen change over 700 ms (`DefaultNavTransitions`),
    where Material's fade-through takes 300 ms.
  - A scratch build with fade-through (90 ms out, 210 ms in) cut 10 add/save round trips from
    933 to 546 frames: −32% RenderThread CPU, −25% CPU in total.
  - Tab switches didn't change: every tap's touch ripple keeps drawing for about 0.9 s
    (53 frames, even on the already-selected tab). New tabs would still appear 0.4 s sooner.
  - It is a visible design change, so it wasn't made here.
- **Emulator notes:**
  - On API 37 a force-stopped app's widget shows Glance's loading layout until the app runs
    again. Both builds do this, so it isn't a regression. An ordinary process death doesn't.
  - While a Glance session runs, `am kill` doesn't end the process. Wait about 50 s after the
    last write to test a real cold start from the widget.
  - With a widget on the home screen, `StartupBenchmark` can still fail with "must not be
    running prior to cold start": the widget's WorkManager job restarts the process between
    `killProcess()` and the launch. Run it without a widget.
- **Macrobenchmark** (`StartupBenchmark`, fresh install, no widget, one pass of 10 cold starts
  each):

  | | Before | After |
  |---|---|---|
  | No profile: initial / full display | 240 / 529 ms | 219 / 514 ms |
  | Baseline Profile: initial / full display | 249 / 482 ms | 263 / 511 ms |

  The two modes moved in opposite directions, within this emulator's noise. Start-up is
  unchanged.
- **Verification:**
  - 250 unit tests (one new), 3 full runs, no failures.
  - Lint: 0 errors. The 2 warnings are the same as before (Gradle 9.8.2, `work-runtime` 2.12.0).
  - Instrumented test passes. `StartupBenchmark` passes on `benchmarkRelease` (R8).
  - Manual smoke test of the R8 build with 5,000 expenses: every passed:
    - every tab
    - category drill-down
    - edit, swipe-delete and undo of an expense
    - overall and category budget editors
    - close, reopen and close again of a month
    - Move surplus; boost and release
    - backup, then restore and undo restore
    - widget renders and updates after a write
    - quick add from the widget on a real cold start (process killed, not force-stopped)

## Skipped-frames check (2026-10-30)

The user saw `Skipped 33 frames!` in logcat on a debug build. No code changed: the message comes
from how a debug build runs its first frame, and a release build stays far below it.

- **The logged launch:** Android Studio's Run on a new DB, right after a build. First frame
  +1.83 s, content +2.92 s, and `Skipped 33 frames` 33 ms after `Displayed`.
- **What the message means here:** Choreographer logs lateness of 30 frames or more when a frame
  starts. Frame 1 is not stuck on anything of its own; it waits for frame 0, whose composition,
  measure and layout all run on the main thread. So the number is roughly frame 0's length. No
  lock contention on the main thread, so `by lazy` isn't blocking it.
- **Measured on seeded data** (6 categories, 713 expenses; AVD on an Apple M2; medians of 5–8 cold
  starts). Lateness is `HandleInputStart - IntendedVsync` from `dumpsys gfxinfo framestats`, which
  works below the log's threshold:

  | Build | Frame 0, main thread | Worst lateness (max) | Content |
  |---|---|---|---|
  | Debug | 156 ms | 9.9 frames (10.4) | 709 ms |
  | Debug, during a Gradle build | 166 ms | 10.8 frames (26.8) | 880 ms |
  | Debug after `cmd package compile -m verify` | 80 ms | 5.5 frames (6.6) | 498 ms |
  | Release, sideloaded, not compiled | 25 ms | 2.8 frames (6.8) | 262 ms |
  | Release, Baseline Profile only | 16.5 ms | 2.4 frames (4.7) | 197 ms |

- **Why debug is slow:**
  - Debuggable apps skip dexopt at install (`status=run-from-apk`; the same `adb install` gives a
    release build `status=verify`), so ART verifies classes at runtime on the main thread. That is
    about half of frame 0.
  - The rest is interpreted code without R8 or the profile.
- **The 33:** not reproduced exactly in about 100 cold starts. Android Studio's sequence (install,
  force-stop, start) on an idle Mac gives about 1 s to first frame. The launch overlapping the
  start of a Gradle build took 1.81 s to first frame and 2.50 s to content, and the worst lateness
  seen in a build was 26.8 frames. Load on the Mac and the post-install busy period fit, but the
  log line itself didn't appear.
- **Release has no hot spot:**
  - First open of each screen, worst main-thread frame, Baseline Profile only: 3.7–13 ms, and
    16–27 ms for whichever screen is the first navigation of the process. Spending's own cost is
    9 ms.
  - The profile journey runs without budgets or expenses, so `SummaryCard` and the budget rows
    aren't in it. Overview's Ready frame was still 12.8 ms, against 11.4 ms with the runtime
    profile merged, which is within noise.
- **Considered, not done:**
  - Moving Room and DataStore creation off the main thread: creating the ViewModel is about 4% of
    frame 0 in debug.
  - The nav graph is about 7% of frame 0 in debug, and it is already remembered.
  - Composing the bottom bar in frame 0 (`currentBackStackEntryAsState()` is null then, so the bar
    arrives in frame 1): this moves work into frame 0 rather than removing it, and would flash the
    bar over Add expense on a quick-add launch.
  - Extending the profile journey: no measurable gain here. Regenerating it uninstalls the app.
- **For measuring performance:** use the `benchmarkRelease` variant. Debug numbers mostly measure
  ART running unverified code.
- **Emulator notes:**
  - `adb install -r` over a foreground app makes the system relaunch it, so a following `am start`
    only reaches the running activity and no `Displayed` is logged. Force-stop first, as Android
    Studio does.
  - `compile -m speed-profile` after some launches merges the runtime profile too. For the
    Baseline Profile alone, run `pm art clear-app-profiles`, then the profileinstaller broadcast,
    then compile, before the first launch.
  - Android Studio's `traceconv` turns a Perfetto trace into text (`traceconv systrace`). Its
    `trace-processor` binary is a server, not a SQL shell.

## Latvian (2026-10-30)

- **Q26 — Choosing the language:** the app follows the device, with no control inside it. Android
  13+ gets the system's per-app setting from `generateLocaleConfig`. An in-app picker for every
  version would have needed AppCompat, plus changes to `MainActivity` and the theme.
- **Resources:** `values-lv/strings.xml` has every translatable string. Format-only strings are
  `translatable="false"`. `res/resources.properties` tells AGP that `values/` is English. The
  generated locale config lists exactly `en` and `lv`.
- **Wording rules** (also at the top of the file):
  - Months arrive as "Aprīlis 2026" and category names as typed, so both are always nominative.
    Sentences that would need another case are reworded so the inserted text stands alone: after
    a colon, in quotes, or as the subject. "Close %1$s" is "Noslēgt: %1$s", and "Delete %1$s?" is
    "Dzēst kategoriju „%1$s”?".
  - Amounts use a form that needs no agreement with the number: "Atlikums: %1$s".
  - Plurals need `zero`, `one` and `other`. `one` also covers 21 and 31, and `zero` covers 0,
    10–20 and 30, so every item keeps its number. October's "× 31 diena" uses `one`.
  - Buttons use the infinitive and messages the formal address (Ievadiet).
- **Terms:**

  | English | Latvian |
  |---|---|
  | Overview | Pārskats |
  | Spending | Izdevumi |
  | Surplus | Pārpalikums |
  | Boost | Papildinājums |
  | Close / reopen a month | Noslēgt / atvērt no jauna |
  | Debit (overspending) | Parāds |
  | Backup / restore | Rezerves kopija / atjaunot |

  "Atlikums" is kept for what is left this month. It is also the word for a bank balance, which
  the app says surplus isn't.
- **Which language a device gets** (measured on the emulator):

  | Device languages | Text | Numbers and dates |
  |---|---|---|
  | `lv` | Latvian | Latvian |
  | `en, lv` | English | English |
  | `de` first, in any order | English | German |

  `[de, lv]` doesn't reach Latvian: library resources ship German, so Android counts German as
  supported and picks it, and the app's own strings fall back to English. The mix of English text
  and German formats is how the app has always looked on a German device. `androidResources.localeFilters`
  would change this, and it was left alone as nothing asked for it.
- **Widget and language changes:** Android does send a widget update when the system language
  changes, but it only worked with the process dead. Measured with the receiver disabled:

  | Process when the language changes | Without `LOCALE_CHANGED` | With it and `languageChanges` |
  |---|---|---|
  | Dead | redraws | redraws |
  | Cached, no session open | stale | redraws |
  | Glance session open | stale, at least 147 s | redraws |

  Cached processes last for hours, and a session is open for about 45 s after any app start, so
  both are ordinary cases. Staleness otherwise lasted until the next data change or midnight;
  opening the app doesn't help, because `WidgetRefresher.start()` does nothing in a live process.
  `WidgetRefreshReceiver` now listens for `LOCALE_CHANGED`, which Android 13+ also sends for a
  per-app change. A live session needs more than `updateAll`: its text is resolved while
  composing, so `BudzetsWidget.languageChanges` keys the content and forces a new composition.
- **Bottom bar:** at 360 dp, "Pārpalikums" was cut off at normal font size, and three labels were
  at font scale 1.3. Labels now shrink to fit with `autoSize`, between 8 sp and the style's size,
  so English keeps its size. The 8 sp floor is scaled by the font setting, and icons-only still
  starts at 1.5. On `benchmarkRelease`, 28 interleaved cold starts each: frame 0 21.1 ms with
  shrinking, 22.1 ms without; content 188 ms and 180 ms. That is within noise.
- **Currency list:** sorted with `Collator` for the locale, because plain character order put
  Č, Š and Ž after Z.
- **Unrelated test fix:** `SurplusViewModelTest`, "releasing a boost…", failed 5 of 12 runs on
  untouched `b915f2f`. `boosts` and `ledger` are separate Room flows under `combine`, so its
  `boosts.isEmpty()` could match before the ledger updated. It now waits for both. Only the test
  was wrong; the screen corrects itself on the next emission.
- **Verified:** 257 tests ×3, lint 0 errors. On the emulator, every screen in Latvian with a real
  system language change, starter categories, comma amounts, backup and restore dialogs, the date
  picker and the widget; the per-app override both ways; `benchmarkRelease` in Latvian. APK about
  18 KB larger. Not checked by a second reader: the translation was written by Claude Code and
  needs a native speaker's read. `Journeys.kt` selects English text, so regenerate the Baseline
  Profile on an English AVD.
- **Emulator notes:**
  - `settings put system system_locales` doesn't survive a reboot. Change the language through
    Settings; the app's own language can be set with `cmd locale set-app-locales`.
  - `am kill` leaves the process alive while a Glance session runs, so check `pidof` before
    calling a process dead.

## Closed months, deleting categories, one-off boosts (2026-10-30)

- **The finding:** closed months weren't frozen. `BudgetRepository.summarize` always re-resolved a
  month from live configs, and `MonthClosure.snapshot` was written but never read for its budgets.
  A budget saved from a closed or earlier month changed that month and marked it "changed since
  closing". Archiving during an early-closed month dropped the category from it, unarchiving put
  it back, and a new category appeared as a row and a filter chip in every past month.
- **Q27 — Closed months:** a closed month reads its budgets from its snapshot, so budget and
  category changes can't reach it. Spending and boosts stay live, so a corrected expense is still
  flagged and closing again still works (Q3). The Budgets tab is read-only for a closed month,
  and showing a monthly amount only, because the snapshot keeps no daily or weekly targets. To
  change one, reopen it.
- **Q28 — Deleting a category:** available on every category in an open month. Without history the
  row goes, as before. With history a hidden row stays, because closed months, old expenses and
  the ledger name it and every reference is RESTRICT. Expenses in open months stay and count,
  marked "(deleted)". Its surplus merges into Unallocated, debts included. Archive stays as the
  undoable option. Delete can't be undone.
- **Q29 — One-off boost:** money from outside the budget, added to a month. It lands in
  Unallocated at once and changes no budget figure until it's moved or used for a boost.
  We chose this over raising the month's overall budget, because that money couldn't have been
  given to a category until the month closed.
- **Q30 — Which months can take one:** any month that isn't closed. It can be removed until that
  month closes, as long as Unallocated still holds the money.
- **Implementation:**
  - `SurplusDao.observeClosureSnapshot` is one joined query rather than the existing mapper over
    two flows (a deviation from the plan), so a close or reopen is never seen half done.
  - A deleted category's pocket merges into Unallocated only when balances are read
    (`SurplusLedger.merged`). Closes, re-closes and reopens still post to its own pocket, so what
    a month recorded never drifts and `MonthFinalizer` needed no change beyond `reopen`'s shortfall
    check. Two alternatives were rejected. A transfer at delete time would leave a closed month's
    credit on an empty pocket, so reopening it would be refused forever. Redirecting closes to
    Unallocated would make every closed month with that category show as changed.
  - Archive and delete start at `ClosingSchedule.firstOpenMonth`, not the current month, so a
    category stays in a month closed early if that month is reopened.
  - One-off boosts are ledger entries (`ONE_OFF_CREDIT`, `ONE_OFF_REVERSAL`), so no new table.
  - `OneOffBoostRoute` is a plain object, not the planned route with a month: nothing passes one.
  - Database v3 adds `categories.deletedAt`. Backup format 2 adds it to categories, along with the
    new ledger types. Version 1 files still restore. Older apps report a v2 file as too new.
- **Behaviour to know:**
  - Reopening puts a month back on live budgets. A budget saved from an earlier open month after
    closing shows up then. In testing, September reopened at the new €1,500 and closed again at
    +€1,010 instead of +€510.
  - A month already "changed since closing" because of a budget edit goes back to Closed with its
    closing figures. Nothing was posted for that drift, so the ledger stays correct.
  - Deleting mid-month drops the category's budget from that open month, as Archive does. With an
    overall budget the amount joins "not assigned to a category"; without one the total falls.
  - A closed month no longer lists a category that had no budget and no spending when it closed,
    because the snapshot doesn't hold one. That is what keeps later categories out of it.
- **Verified:** 325 tests ×3 (68 more than before), lint 0 errors. On the emulator, a v2 database with September
  closed by the old build upgraded in place. September's Overview, month review, Budgets and
  Spending were then identical, line by line, after changing the overall and a category budget
  from August, adding a category, archiving one and deleting one with history. Also: one-off add,
  remove and closed-month refusal, boosting from it, closing October with spending on a deleted
  category (figures checked by hand), reopening and re-closing September, and backup, wipe and
  restore. The new screens in Latvian at 360 dp. `benchmarkRelease`: one-off, delete, backup and
  the widget, no crashes. The new Latvian strings need the same native speaker's read.
- **Emulator notes:** a scrolled list leaves the month row under the app bar, where a tap lands on
  the bar. Scroll to the top before tapping "Next month" in a script. The AVD had no app installed
  at the start, only `lv.kristapsbe.budzets.test`. It was left that way.

## Widget pace and power (2026-10-31)

- **The cost model:** an update with no live session starts a Glance session, which is a WorkManager
  job. It stays open 45 s after drawing (5 s if the device is idle), for about 0.2 s of CPU. That
  timeout is `@RestrictTo(LIBRARY_GROUP)`, so the only way to spend less is to start fewer sessions.
- **Measured** on `benchmarkRelease`, API 37, same AVD and data before and after:

  | | Before | After |
  |---|---|---|
  | Cold app open, nothing changed | 1 job, 45.5 s; 21 s wake lock charged | **no job** |
  | Alarms that can wake the phone | 1 a day (`ELAPSED_WAKEUP`, after any reboot) | **0** |
  | Allowed lateness of the midnight alarm | up to 1 h | 15 min |
  | Save an expense → widget | 3.3 s, 1 job | 3.1–3.3 s, 1 job |
  | Midnight, phone awake | updated 20 s after the alarm's time | within 18 s (same) |
  | Waking from forced Doze | up to about 31 s | up to about 31 s (same) |
  | 12 min idle, asleep then Doze | app absent from the stats | app absent from the stats |

  The save times include going home and polling the screen. They're an upper bound, not the
  update's own speed. An emulator can't give mAh, so these are counts and durations.
- **Changes:**
  - **Start-up refresh only when the alarm is lost.** It existed only to re-arm an alarm lost to a
    force-stop, yet it ran a session on every cold start. `WidgetSchedule.isArmed` uses
    `FLAG_NO_CREATE`: a force-stop clears the PendingIntent, so a missing one means the alarm is gone.
    `cancel` now cancels the PendingIntent too, because it otherwise outlives the alarm.
  - **`updatePeriodMillis="0"`.** The period is a wakeup alarm, the only thing that could wake the
    phone for this app. A force-stopped app misses it anyway, and Android still sends an update when
    a widget is added and after a reboot. `refreshAll` arms the alarm before `updateAll`, so a failed
    update can't lose it.
  - **`TIMEZONE_CHANGED`** re-arms the alarm for the new zone's midnight. `TIME_SET` stays out,
    because network time sync can send it repeatedly and each one would start the process.
  - **`setWindow`, 15 min, instead of `set`.** This is a judgement call, not a measured win. `set`
    allows delivery 75% of the wait late, capped at exactly 1 h on API 37, but the alarm fired on
    time in the one test. It stays because it costs nothing, is still non-waking, and API 28–30
    (which the app supports) couldn't be measured. It didn't change the delay after a wake.
- **Not changed:**
  - Session length: shortening it needs restricted API that can break on any Glance update.
  - Holding updates until the app closes: the 45 s session would start just as you leave, so
    screen-off time would go up.
  - Skipping sessions when the shown state is unchanged: most writes change it, so this only adds
    queries.
- **Behaviour to know:**
  - The delay after a wake belongs to Android, which holds a non-waking alarm. Delivery ranged from
    instant to about 31 s on both builds. Once delivered, the widget updates within 0.3 s.
  - A crash within 500 ms of saving leaves the widget stale until the next change or midnight.
    Before, the next app start would have fixed it.
- **Verified:** 329 tests ×3, lint 0 errors. On the device: force-stop clears the alarm, and opening
  the app re-arms it with one session. A time zone change moved it from 00:01 Riga to 00:01 Tokyo. A
  reboot restored it with no wakeup alarm. Removing the last widget cancels it, and adding a first
  one with the process alive draws, re-arms and still takes saves. No crashes.
- **Emulator notes:**
  - An emulator run from Android Studio closes with the IDE. Don't drive one that's running: it may
    be in use. A throwaway AVD works alongside it (`ANDROID_AVD_HOME` pointing at a scratch folder,
    with a copy of `config.ini`, `-port 5556`, and `-s emulator-5556` on every adb call).
  - That second emulator crashed seconds after the IDE closed, in its gRPC layer, right after
    logging that netsim had gone. Netsim is shared, so it can't be assumed to survive the other one.
  - A leftover `hardware-qemu.ini.lock` from a dead process doesn't stop an AVD from booting.
  - `cmd alarm set-time` and `set-timezone` work from the shell without root, with `auto_time` off.
  - Don't change the date while a session is alive: it keeps its own "today", so nothing redraws.
  - Glance skips a redraw when nothing changed, so `AppWidgetServiceImpl`'s "Trying to notify widget
    update" line can't prove an alarm didn't arrive. Check `dumpsys alarm` for that.

## Month swiping, dragging and swiping categories (2026-10-31)

- **Q31 — Who gets a sideways swipe:** a row takes a swipe left. A swipe right on a row goes to the
  previous month, and everywhere else both directions change month. So a long Spending list can
  go back a month from anywhere, but going forward needs a day header or the month row.
- **Q32 — Month swipe:** a true pager, with the neighbouring month's real figures under the finger,
  on Overview, Spending (with its category drill-down) and Budgets. Not the Boost and One-off forms.
- **Q33 — Dragging categories:** long-press, with no handle. When the hold registers, the row wiggles
  once and keeps a border until it's let go. Budgets tab only, where categories are managed (Q13).
- **Decided along the way:**
  - A category swipe still shows the confirm dialog: deleting can't be undone (Q28), and a stray
    month swipe can land on a row. Expenses stay immediate with Undo.
  - Row swipes are stricter than Material's on both lists: past 40% of the row, or a fling of at
    least 1000 dp/s after 56 dp, where Material takes 56 dp or 125 dp/s. **This changes how expense
    swipes feel.**
  - "Move up" and "Move down" stay in the menu. They're TalkBack's way to reorder.
  - The chip row keeps its own swipes. Left to the pager's defaults, flinging past the end of the
    chips moved seven months in eight flings.
- **Implementation:**
  - `MonthPager` pages are absolute months. The ViewModel's month is the source of truth: arrows
    change it and the pager follows, a swipe moves the pager and reports where it stopped.
  - `MonthStates` keeps one `stateIn` per month, because a page's figures have to survive a rotation
    or an editor for the list to restore its scroll position. `uiState` stays for the top bar, FAB
    and dialogs, and skips Loading so they don't flicker.
  - `beyondViewportPageCount = 0`: only the visible page is live, so at rest this does the same
    database work as before.
  - `SwipeToDelete` replaces `SwipeToDismissBox`, which claims a drag in both directions even with
    one turned off, so a swipe right could never reach the pager.
  - `sh.calvin.reorderable:reorderable:3.1.0` (2026-04-20, Apache-2.0, pure Compose) does the drag.
    It's the first third-party UI library here. It handles auto-scroll at the edges and the
    first-visible-item jump, and the app declares no permissions, so it can't reach the network.
- **Deviations from the plan:**
  - Arrows jump rather than slide. Touching a pager while it slides stops it and swallows the tap,
    and the arrow has moved away: 3 quick taps moved 2 months, 14 moved 2. The pager now waits for
    the month to load and then jumps, so no empty page shows and an arrow is always under the
    finger. 6 taps at 11 a second land, on a debug build. At 16 a second some are lost.
  - The click stayed on `ListItem` rather than moving to a wrapping `Box`. `ListItem` merges its own
    semantics, so TalkBack would have had a button with no name beside a name it couldn't press. The
    wiggle's layer therefore also turns the touched area, which is harmless: pointer deltas are
    measured in one transform, and nothing checks bounds once the drag has started.
  - `settledPage` isn't what it sounds like: it changes when a drag hands over to its fling, before
    the pager stops. Reporting from it lost every swipe, so `MonthPager` watches for idle itself.
  - A month that's been left starts at the top of its list, so its name shows. `rememberLazyListState`
    inside a pager would otherwise bring it back scrolled, with no month in sight.
- **Found while verifying — the profile was mostly dead:** `release` enables R8 through the
  `optimization` block, and the Baseline Profile plugin's `isMinifyEnabled = false` doesn't reach
  that block, so `nonMinifiedRelease` was minified. **8,444 of the committed profile's 12,229 rules
  named obfuscated classes that match nothing in a release.** `build.gradle.kts` now turns it off in
  `finalizeDsl`. The regenerated profile has 23,883 rules, all with real names. Check the rule count
  and for names like `ao0` after regenerating.
- **Measured** on `benchmarkRelease`, AVD `Medium_Phone_API_37.0` on an M2 with `-gpu host`, 16
  categories and 77 expenses, each build compiled with its own profile:

  | Interleaved cold starts, 36 each | Before | After |
  |---|---|---|
  | Initial display, median / P90 | 140.0 / 169 ms | 131.5 / 147 ms |
  | Full display, median / P90 | 187.5 / 226 ms | 178.5 / 199 ms |
  | APK | 4.93 MB | 5.18 MB |

  These combine the new code and the repaired profile, so they don't price the pager alone.

  | `StartupBenchmark` on the new build, 10 each | No profile | Baseline Profile |
  |---|---|---|
  | Initial display | 226.7 ms | 190.5 ms |
  | Full display | 494.8 ms | 380.7 ms |
  | Frame CPU P50 / P90 / P99 | 2.7 / 17.3 / 78.8 ms | 3.2 / 17.6 / 90.1 ms |

  12 month swipes: Overview 3.19% janky of 439 frames, P99 20 ms; Spending 3.06% of 425, P99 21 ms.
  A never-visited month after a cold start had its figures in the first screenshot of a drag.
- **Verified:** 367 tests ×3 (38 more than before), lint 0 errors, `StartupBenchmark` passes. On the
  device: both swipe directions on all three tabs and in the drill-down, including from a scrolled
  list; chips; arrows and far jumps; delete, Undo and Cancel; a hold with and without moving
  (measured: no border at 250 ms, ±0.95° tilt, settling to 0°); auto-scroll at both edges; the order
  after a force-stop, on Overview and in the chips; closed, archived and deleted rows; rotation,
  returning from an editor, and "Don't keep activities"; Latvian at 360 dp. The three gestures again
  on R8. No crashes.
- **Not verified:** TalkBack can't be exercised on the AVD. The pager reports a page count of 120,000
  to accessibility services, which may be announced oddly. A real phone's feel, especially of the
  wiggle at full speed: it was only measured here, not watched.
- **Emulator notes:**
  - `-read-only` discards everything on exit, so the app and data on the AVD stay as they were.
  - A chain of `adb shell input tap` with no sleep fires about 16 taps a second, faster than anyone
    can. Don't read lost taps from that as a bug without measuring by spacing.
  - zsh doesn't split unquoted variables, and `timeout` isn't installed.
  - `Medium_Phone_API_37.0`'s long-press timeout is 400 ms.

## Screen transitions (2026-10-31)

- **Asked for:** going back from a category opened on the overview shrank the screen towards its
  centre. It should fade the way opening does, and the fade should be slightly faster.
- **Cause:** the `NavHost` set no transitions. navigation-compose 2.10.2 fades on open and on the
  back arrow (`tween(700)`), but a back swipe is a separate path, whose default is
  `scaleOut(targetScale = 0.7f)` for the leaving screen and a spring `fadeIn` for the one below.
- **Decided:**
  - Set on the `NavHost`, so it covers every screen and tab switch, not just the category route.
    A category-only fix would have to override both that route and the overview's return
    transition, and would leave the shrink everywhere else.
  - One `navFade` spec, 500 ms, for open, close and swipe. **Opening is faster too**, so the two
    stay identical. `popEnterTransition` and `popExitTransition` default to the enter and exit
    values, so only the predictive pair needs setting beside them.
  - During a swipe the fade follows the finger, and the 500 ms applies once it lifts.
- **Verified:** 367 tests, lint 0 errors. On `Medium_Phone_API_37.0` with gesture navigation and a
  debug build:
  - Held swipes on the category screen and the expense editor, screenshotted with the finger down:
    a full-size crossfade with no shrink. Finishing lands on the screen below.
  - A cancelled swipe returns the category screen, and its chips still work. A quick flick works.
  - Time to the last changing frame, from bursts of screenshots about 200 ms apart:

    | Path | Still changing at | Settled by |
    |---|---|---|
    | Open a category | 353 ms | 558 ms |
    | Back arrow | 488 ms | 700 ms |
    | Tab switch | 651 ms | 852 ms |

    The tab switch runs past 500 ms. The navigation bar's indicator animates in the same frames,
    and the two weren't separated.
- **Not verified:** a release build, three-button navigation, the old build's timings (700 ms is
  from the library source), and how it feels on a real phone.
- **Emulator notes:**
  - To test predictive back, hold the gesture with `input motionevent DOWN`, `MOVE` and `UP`, and
    `screencap` before the `UP`. `input swipe` can't be held.
  - A `screencap` straight after `input tap` shows the frame before the change. Allow 200 ms.
  - The expense editor opens with the keyboard up, and that takes the first back gesture.

## Holding a row mid-swipe (2026-10-31)

- **Reported:** dragging a category left and stopping with the finger down made the whole page lurch
  toward the next month and spring back.
- **Cause:** `SwipeToDelete` claimed the swipe but didn't keep hold of it.
  - In foundation 1.12.1 a drag node that loses a gesture doesn't drop out. The pager and the
    `LazyColumn` wait in `AwaitGesturePickup` until every finger lifts. There's no flag for this.
  - One unconsumed change sends them back to slop detection, measured from the original touch-down,
    so they're already past the slop and the next unconsumed change starts a drag.
  - `horizontalDrag` leaves any change with zero x unconsumed. A moving finger rarely reports one. A
    resting finger reports little else.
  - The pager's first delta is the row's whole travel minus the slop. The row's next sideways change
    cancels that drag, and the pager flings at zero velocity back to its page.
- **Fixed:** `followToLift` replaces `horizontalDrag` and consumes every change for every finger until
  the last one lifts. `drag` wouldn't do: `HitPathTracker` compares local positions, so a change with
  no movement at all still arrives after the row has shifted under the finger. **Don't put
  `horizontalDrag` back.** Expense rows share the component, so they get this too.
- **Fixed in the same gesture:** a fast swipe, a pause of any length and a lift counted as a fling,
  because the tracker never saw the lift and speed is measured at the last sample. A category opened
  the delete dialog and an expense was deleted. The tracker now gets the lift, so its 40 ms reset
  applies. A flick lifted at once still flings.
- **Measured, same scripted gesture on both builds** (row dragged 300 px, then y-only moves, 21 px
  slop at 420 dpi):

  | Finger held down | Before | After |
  |---|---|---|
  | "Next month" arrow, x (944 at rest) | 665, moved 279 px | 944 |
  | November's page | on screen | not on screen |
  | After a few px more sideways | back at 944 | 944 |

  The Robolectric test failed the same way: 84 px for a 100 px swipe, with Robolectric's slop of 16.
- **Verified:** 370 tests ×3 (3 more), lint 0 errors. Two of the new tests failed before the fix. On
  `Medium_Phone_API_37.0`, debug build, no crashes: delete past 40% with the dialog and Cancel; short of
  40%; swipe right to the previous month; swipe left off a row to the next month; a long-press reorder
  with a rest mid-drag; an expense row's held swipe, delete and Undo; a closed month's row both ways.
- **Not verified:** a real phone, where a resting finger's noise is real and not scripted. A release
  build. Handing over to a second finger, because `input motionevent` has one pointer. The `LazyColumn`
  taking over was read from the source and not reproduced: with the fix, 200 px of vertical drift
  doesn't scroll the list, but the old build wasn't tried.
- **Emulator notes:**
  - A closed month with no budgets at closing shows no category rows. Budget it first to test a row.
  - On Spending the summary line also shows the amount, and a swipe there is a plain month swipe, so
    find the row by its category name.
  - A row's text disappears from a `uiautomator` dump once it's swiped off screen. Read the page's
    position from the month arrows.

## Daily amount (2026-11-08)

- **Asked for:** how much can be spent per day and still finish the month within budget, on the
  Overview and on the widget. Spec §5.2 says the pace guide isn't a daily allowance. This is a
  separate figure the user asked for, and the pace guide is unchanged. §5.2 is annotated.
- **Q34 — How it behaves** (both answers were the recommended options):
  - **Fixed for the day.** What was left at the start of today ÷ the days from today to the month's
    end, today included. It doesn't move while today's expenses come in. A second figure does: "€6.00
    left today", or "€3.00 over today". It is recalculated after midnight.
    "Live" was offered too: what's left now ÷ days left. With that, spending exactly the day's amount
    still lowers it until midnight.
  - **Widget:** at medium size the daily amount takes the place of "€x of €y spent". The bar's
    TalkBack description still says it. Large shows both. Small doesn't change.
- **Decided along the way:**
  - Shown for the current month only. Hidden with no budget, or when nothing was left at the start of
    today. Over budget, the status already says so.
  - **Rounded down**, so spending it every day never goes over. Everything else rounds half-up; this
    is the one exception. €200 over 3 days gives €66.66.
  - Spending before today is the month's total less today's. A future-dated expense, possible only
    after a clock change, counts as already spent.
  - "Over today" is red as well as worded, so colour isn't the only signal.
  - **Medium widget:** the daily amount and what's left today go on two lines. One line was cut off at
    2×2 ("€31.30 a day · €2.70 over …"). Two lines are the same height as the old medium layout, which
    had "spent of" and status. The "today" line may wrap: in Latvian at 2×2, "Šodien pārsniegts par
    2,70 €" doesn't fit, and the amount comes last. On a line of its own it starts with a capital
    ("Šodien vēl …").
  - **Large widget:** one line that may wrap to two.
- **Code:**
  - `PaceCalculator.dailyAllowance` and `DailyAllowance` in `Pace.kt`. `Pace` itself is unchanged, so
    no caller gets a "live" figure by leaving out today's spending.
  - `ExpenseDao.observeDailySpending` (grouped by date, on the existing `expenseDate` index, no schema
    change) and `ExpenseRepository.observeDailySpending(month)`.
  - The Overview and the widget read today's total from the month's per-day totals at each emission.
    A query for "today" alone would be bound to the day the flow was built: `MonthStates` keeps a
    month's flow for the ViewModel's life, which can be days in the background. Past months skip the
    query; they never become current again.
  - `OverviewViewModel` takes the `ExpenseRepository` instead of its `hasMonetaryData` flow.
- **Not changed:** an Overview left open across midnight keeps yesterday's figure until the next
  change, as the pace guide and days left already did. The widget's midnight alarm already starts a
  session with the new day.
- **Verified:** 390 tests ×3, lint 0 errors. Emulator `Medium_Phone_API_37.0`, debug build,
  `-read-only`:
  - €900 budget, €180 before the 8th, €4 today: "€31.30 a day · €27.30 left today", matching
    €720 ÷ 23. After €30 more today: "€31.30 a day · €2.70 over today", in red.
  - Widget at 3×2 (the large layout here), worst case including "Groceries over by €20.00": it fits,
    filling the last of the space. At 2×2 (medium): two lines, nothing cut off.
  - Latvian, set as the app's language: the Overview and the 3×2 widget each fit on one line. At 2×2
    the "Šodien" line wraps.
- **Seen, not changed:** in Latvian at 2×2 the headline ("Atlikums: 686,…") and the status line
  ("Atbilst plānam · Atlik…") were already cut off before this change. *Fixed in "Fitting widget
  text".*
- **Emulator notes:**
  - The launcher's resize handles do work with `input swipe`: long-press the widget, then drag a
    handle. So medium can be checked on the emulator after all.
  - `cmd locale set-app-locales <pkg> --locales lv-LV` switches the app and its widget to Latvian
    without changing the device's language.

## Fitting widget text (2026-11-08)

- **Asked for:** fix the Latvian 2×2 widget, where text was cut off with "…". Cut off at 2×2
  (about 180 dp wide on the emulator):
  - the headline: "Atlikums: 686,…", "Pārsniegts par 64,0…"
  - the status: "Atbilst plānam · Atlik…"
  - "spent of" when there's no daily amount: "Iztērēts 964,00 € no …"
  English cut off too, with a longer status ("Watch spending · 22 d…") or a big amount.
- **`SizeMode.Exact` instead of `Responsive`:**
  - Responsive lays out once for each of a fixed set of sizes. Each layout has to fit the narrowest
    widget it stands for, so the medium one had to assume 160 dp, and it couldn't tell whether text
    would fit.
  - Exact lays out for each size the launcher reports (portrait and landscape, so usually two
    compositions rather than three), and `LocalSize` is the real size.
  - Cost: a resize starts a session to lay it out again, where Responsive needed none. On the
    emulator the new layout was there within a second. `SMALL`/`MEDIUM`/`LARGE` are now just the
    sizes where lines are added.
- **`WidgetText`:** measures with `TextPaint`, using the system font and the device's font scale
  (`TypedValue.applyDimension`, which applies Android 14's non-linear scaling). The launcher draws
  the text, so it can't be measured there. Text may take 94% of the width, in case a launcher's font
  runs wider.
- **Headline:** the largest of 22/20/18/16 sp that fits (18/16/14 at the small size). If even the
  smallest doesn't fit, it takes two lines from medium up. Latvian amounts use non-breaking spaces
  (CLDR), so the amount moves to line 2 whole: "Pārsniegts par" / "64,00 €". The small size keeps one
  line, because it has no room for two.
- **Status:** one line if it fits, otherwise the status words and days left on two ("Atbilst
  plānam" / "Atlikušas 22 dienas"). A third line is allowed only if the words alone don't fit.
  English 2×2 "On track · 22 days left" stays on one line; "Watch spending" splits.
- **"Spent of"** may wrap to two lines. It shows at medium only when there's no daily amount, so the
  daily lines' room is free.
- **Tests:** `WidgetFitTest` uses NATIVE graphics, so text is measured with real fonts. It covers the
  measuring, Latvian and English at 2×2, a wide widget, and Latvian over budget. `WidgetContentTest`
  stays in Robolectric's default mode, where text has no real width, so everything there "fits".
- **Verified:** 397 tests ×3, lint 0 errors. On the emulator in Latvian, nothing ends in "…":
  - 2×2 within budget: "Atlikums: 686,00 €" smaller, status on two lines.
  - 2×2 over budget: two-line headline, "spent of" and status, with room to spare.
  - 3×2 with an over-budget category.
  - 2×1.
  English 2×2 and 3×2 look as before.
- **Not verified:** a real phone, other launchers' fonts, and large font scales.

## Spending by month (2026-11-13)

- **Asked for:** a stacked chart of spending per month. The largest category goes on top of each
  month. The same category is visually joined from month to month. A dashed line shows the month's
  budget.
- **Q35–Q38** (all four were the recommended options):
  - **Q35 Where:** a new screen, opened from a chart icon in the Overview's top bar. It has a back
    arrow and no bottom bar, and the five tabs are unchanged. Overview and Spending show one month at
    a time, and a sixth tab is more than Material recommends.
  - **Q36 Which months:** every month from the first expense to the current one, gaps included,
    and the current one although it isn't over. It scrolls sideways and opens on the newest month.
  - **Q37 Budget line:** the budget including surplus boosts (`overallEffective`, the Overview's
    "spent of €X"). A closed month uses its snapshot. No line without a budget.
  - **Q38 Reading:** tap a month to list its categories, largest first, with the total and the
    budget. Tapping a category in that list, or its chip in the legend, highlights its band across
    all months and fades the rest. Tapping it again clears the highlight.
- **Form:** a ribbon chart, drawn by hand on a Compose `Canvas`. Chart libraries (Vico and the
  others) have no ribbons. No new dependency, no schema change.
- **Decided along the way:**
  - Equal amounts stack in category display order, so they don't swap places between months.
  - A ribbon joins a category only between neighbouring months it has spending in both. It is
    drawn behind the bars.
  - **Colours:** a fixed 8-colour categorical palette (`ui/theme/ChartColors.kt`), not the theme.
    Dynamic colour gives related tones, and a chart needs hues that stay apart. The values are the
    dataviz reference palette, light and dark, in the order validated for neighbouring pairs,
    including colour-blind simulation. They were validated against near-neutral surfaces
    (`#fcfcfb`/`#1a1a19`). Not re-run against Material You surfaces: no `node` here.
  - Colour follows the category, assigned in display order, not by rank. With more than 8
    categories, the 8 spent on most over all shown months keep their own colour, and the rest share
    one grey "All other categories" band, stacked by size like the others. Colours are never
    generated or reused.
  - **Marks:**
    - bars are 24 dp, with a 2 dp gap between segments and the top rounded
    - ribbons are the category's colour at 30%
    - gridlines are solid hairlines, so dashes only ever mean "budget"
    - while something is highlighted, its ribbon goes to 55% and everything else fades
  - **Axis:** whole currency units ("€250"), the lowest round top in 2–4 steps of 1/2/2.5/5 × 10ⁿ
    (`ChartScale`). The labels stay put while the plot scrolls.
  - The "Budget" key in the legend shows only if some month has a budget line.
  - **Not by colour alone:**
    - each month is a TalkBack tab described in words ("September 2026: €1,125.00 of €1,000.00
      spent")
    - the breakdown says "Over by …" with an icon
    - a highlighted chip or row has a tick
  - The current month is labelled "(so far)". The range is fixed when the screen opens, so a
    screen left open across midnight at month's end doesn't add the new month until it's reopened.
- **Code:**
  - `ExpenseDao.observeMonthlySpending` (grouped on `substr(expenseDate, 1, 7)`)
  - `SurplusDao.observeClosureSnapshots`, with `month` added to `ClosureSnapshotRow`
  - `BudgetRepository.observeMonthSummaries(until)`, which runs each month through the same
    `summarize` as `observeMonthSummary`, so closed months, boosts and archived categories match
    the Overview exactly
  - `SpendingHistory.stacks` (pure, domain)
  - `ui/history/`: ViewModel, screen, `SpendingChart`, `ChartScale`
  - `MoneyFormatter.formatWhole`
  - a new `SpendingHistoryRoute` and drawable `ic_stacked_chart`
  - new strings, with Latvian, join the translation awaiting the user's read
- **Baseline Profiles:** not regenerated. The two rules whose signatures changed
  (`OverviewScreen`, `OverviewActions.<init>`: one more lambda) were edited by hand. The new screen
  isn't on the start-up path.
- **Test flake found and fixed:** with the new ViewModel test, about one full run in three failed
  in a ViewModel test's teardown with "Dispatchers.Main is used concurrently with setting it".
  - Cause: a `viewModelScope` with a `flowOn(Dispatchers.Default)` producer was still finishing on a
    Default thread, and resumed its collector through Main while `resetMain` ran. Cancelling alone
    didn't help (1 in 6 still failed).
  - Fix: `ViewModelTest.clearedAfterTest()` cancels and joins the scope before Main is reset. The new
    test uses it.
  - Unchanged `HEAD` showed no such failure in 6 full runs. Existing ViewModel tests can adopt the
    helper if the race ever shows up there.
  - `WidgetStateFlowTest` failed once in those 6 baseline runs (an expected total off by €0.50). That
    is pre-existing and not looked into.
- **Verified:**
  - 432 tests (35 new), the full suite 6 times in a row clean after the fix, plus 12 runs of the
    two ViewModel classes. Lint 0 errors.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build, 8 months of seeded data: April
    without a budget, closed June (snapshot €850 against a €900 config), September over budget,
    and a €50 boost in October. The checks:
    - it opens on November, and the ribbons cross where the ranking changes
    - the dashes are at €850, €900, €1,000 and €1,050
    - tapping September lists it with "Over by €125.00"
    - highlighting Fun works
    - dark mode, Latvian and font scale 1.5 work
    - the selection and highlight survive a configuration change
    - the TalkBack descriptions are right (`uiautomator dump`)
    - back returns to the Overview
  - R8 release build with a throwaway key: the chart opens and draws, with no crash.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

### Surplus by month (same day)

- **Asked for:** a second chart showing whether the user is positive or negative in surplus terms.
- **Q39–Q42** (all four were the recommended options):
  - **Q39 What:** one bar per month above or below zero, for what the month added to or took from
    the saved surplus, and a line for the running total.
  - **Q40 Unclosed months:** a past month that isn't closed counts as if it were closed now. Its bar
    is lighter, with an outline. An unclosed month with no budget shows nothing: closing it would
    only turn spending into debits, which is why `ClosingSchedule` skips such months.
  - **Q41 Current month:** left out while it's under way: mid-month most of its budget is merely not
    spent yet. *Decided along the way:* if the user has closed it already, it's shown.
    *Superseded on 2026-11-19 by Q45:* the current month is shown as it stands now.
  - **Q42 Placement:** under the spending chart. The months line up, one `ScrollState` drives both
    charts, and the selected month is shared. The breakdown gains the month's surplus lines.
- **A month's result** (`SurplusHistory`, pure domain) has three parts:
  - **Closing part:** what its closes posted (`closureNet`, re-closes included) for a closed month,
    or `closingEffect(summary)` for an open past month with a budget. `MonthFinalizer.preview` now
    calls the extracted `closingEffect`.
  - **Boosts:** the month's boosts funded by the surplus (`BOOST_RESERVE`/`RELEASE`, by
    `targetMonth`).
  - **One-offs:** the month's one-off boosts (by `targetMonth`).

  Boosts and one-offs are in the surplus already, closed or not. With them counted, a boosted month
  is measured against its base budget: €1,000 budget, €50 boost, €810 spent gives +€190.
- **The close screen shows a different figure for a boosted month.** It shows the closing part only
  (+€240 in that example). The breakdown splits the result whenever a month has boosts or one-offs:
  "Closing the month: +€240.00 · Boosts from the surplus: −€50.00". This turned up on the emulator.
- **Running total:**
  - It starts from what months before the chart gave, which is rare.
  - Transfers net to zero across pockets.
  - With every finished month closed, and no boosts or one-offs for the current month or later, it
    ends at the Overview's saved surplus. A test checks this with `MonthFinalizer`'s own entries.
  - It runs through the unclosed months' projections, so until those are closed it can differ from
    the saved surplus.
- **Marks** (dataviz):
  - Bars use the diverging pair: blue above zero, red below. These are fixed colours
    (`ChartColors.positive`/`negative`), not the theme's.
  - Bars are 24 dp, rounded at the end away from zero.
  - The zero line is a step stronger than the gridlines; the spending chart's baseline now is too.
  - The total is a 2 dp line in `onSurface`, with ringed 8 dp dots.
  - Words carry the sign ("Added", "Took", "would take"), and taking is red with a warning icon.
  - The legend shows "Not closed yet" only when there is such a bar.
- **Code:**
  - `MonthChartFrame`: the axis, scrolling, gridlines, selection column, TalkBack tabs and month
    labels, now shared by both charts. Its axis width is the wider of the two charts' labels, so the
    plots start at the same x.
  - `ChartScale.around(min, max, …)`: renamed from a second `of` overload, which three `Int`
    literals silently resolved to the old `of(max, unit, maxSteps)`.
  - `SurplusChart`
  - `signed()` in `ui/surplus` is now internal and reused
  - `SpendingHistoryViewModel` also reads `surplus.ledger` and `closedMonths`
  - 18 new strings, with Latvian, join the translation awaiting the user's read
- **Verified:**
  - 453 tests (21 new), 6 clean full runs. Lint 0 errors.
  - Emulator, `-read-only`, with the same seed plus June's real closure entries (net +€35). The
    numbers check out:
    - Jul +€95, Aug −€50 and Sep −€125 are lighter; June is solid
    - October was closed through the app, after which it is solid and still +€190, shown as
      +€240 − €50
    - the total runs €80 → €115 → €210 → €160 → €35 → €225, and €225 is the ledger's total
  - The two charts scroll together and line up.
  - Tapping a surplus bar selects the month in both charts.
  - Dark mode, Latvian and font scale 1.5 all work.
  - R8 release: a backup made in the debug build was restored into the release build (2 closed
    months came through), and the surplus chart draws, with no crash.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

## Debt, and amounts that aren't set (2026-11-15)

- **Asked for:** negative surpluses should feel like debt that has to be paid down, and a category
  with no amount set should be treated as if it were set to 0.
- **Q43–Q44** (both the recommended options):
  - **Q43 How debt bites:** it comes out of the month under way. The alternative was to show it and
    leave the month's figures alone.
  - **Q44 No amount = 0:** for categories only. A month with no budgets at all keeps its "No budget
    for this month" card and still isn't offered for closing.
- **No ledger, database or backup change.** Closing still posts `budget + boosts − spent` per pocket.
  Debt is read from the pocket balances and applied when figures are shown.
- **Rules:**
  - Debt is the size of a pocket's negative balance, after deleted categories merge into
    Unallocated (Q28).
  - It comes out of the current calendar month only, while that month is open and has a budget.
    Closed, past and future months show plain figures.
  - A category's debt lowers that category's amount and the overall one. Unallocated debt lowers the
    overall one only. Savings in other pockets are not netted against it.
  - An archived category in debt gets a row in the current month.
  - Debt is what the ledger says now. An earlier month that isn't closed has neither added to it
    nor paid it off; the "isn't closed yet" banner sits above.
  - A category with no amount counts as zero in any month that has a budget.
- **Decided along the way:**
  - In a month with no budget at all, every row keeps the grey "No budget · €X spent" and nothing
    is "over", an explicit €0 included. Otherwise a fresh install would open with every category
    red, next to a card that says the month has no budget.
  - Saved surplus (pockets above zero) and debt (pockets below) are shown side by side on the
    Overview, the Surplus tab and the widget, never netted. The surplus chart's running total is
    still the net. *Amended on 2026-12-12 by Q63:* a closed month's Overview page shows both as
    they stood at that month's end; every other month, and the Surplus tab and widget, show today.
    *Amended again the same day by Q65:* every past month's page shows its own end, closed or not;
    only the current month (unless closed early) and later months show today.
  - "Debt" is used for a balance below zero. What a month took from a pocket in the review reads
    "overspent", because it's debt only if the pocket ends below zero. The review says which:
    "Pays off its €40.00 debt", "Pays off €25.00 of its debt; €15.00 is still owed", "Leaves it
    €20.00 in debt". Only for a month that can be closed now.
  - **Pay off** on a pocket in debt opens Move surplus with the pocket as destination and the amount
    filled in: what it owes, or the source's balance if that is less. A pocket in debt is always a
    destination, an archived category's included. The button is hidden while nothing is saved.
  - The widget's last line is the debt while anything is owed, otherwise the saved surplus. Both on
    one line would be cut off in Latvian.
  - Debt larger than the budget reads "Over by", with "spent of" against zero rather than a negative
    amount. Pace says "Over budget", not "No budget set": whether there is a budget is asked before
    debt.
  - The Budgets tab shows "No amount set" with €0.00 as the monthly amount.
- **Code:**
  - `CategorySummary.debt`, `available`, `left`; `isOver` reads `left`. `remaining` is unchanged and
    is what `closingEffect` posts, so a summary with debt closes exactly like one without (tested).
  - `MonthSummary.otherDebt`, `debt`, `overallAvailable`, `overallLeft`, `carrying(debts)`.
  - `MonthSummaryCalculator.withDebt`: the one place that decides whether a month takes debt. The
    Overview and the widget both call it.
  - `SurplusLedger.debts`, `saved`, `owed`.
  - `PaceCalculator.pace` and `dailyAllowance` read `overallAvailable` / `overallLeft`. Signatures
    are unchanged.
  - `OverviewViewModel` passes the ledger it already reads through `MonthFigures`; no new query.
  - `MoveSurplusRoute.to`, `MoveSurplusViewModel.ARG_TO`, `Editing.payingOff`.
  - `CloseLine.balanceBefore` and `DebtChange`; `isUnbudgetedSpending` is gone.
  - Strings: `amount_debit` became `amount_debt` (balances) and `amount_overspent` (a month's
    effect); `close_line_no_budget` is gone. `move_explanation` no longer says moving changes no
    month's budget, since paying off a debt now does. New Latvian strings join the translation
    awaiting the user's read ("parāds", "nomaksāt", "pārtērēts").
- **Baseline Profiles:** not regenerated. Rules for the constructors and composables whose
  signatures changed were rewritten by hand in both files, from `javap` on the compiled classes:
  `CategorySummary`, `MonthSummary`, `OverviewUiState.Ready` (stale since the daily amount),
  `MonthFigures`, `SurplusUiState.Ready`, `CategoryRowItem`, `SurplusShortcut`. Rules were added
  for `withDebt`, `debts`, `saved`, `owed` and the new `MonthSummary` getters.
- **Found, not changed: reopening a month that paid off a debt is refused.** `MonthFinalizer.reopen`
  refuses whenever the reversal would leave a pocket below zero, and says its surplus "has already
  been moved or used for a boost". When the pocket was in debt before the month closed, the
  reversal only brings that debt back, and nothing was moved. This predates the change (the ledger
  rules weren't touched). A fix that never refuses where today's rule allows: refuse only if, with
  the month's closure entries left out, some transfer out or boost was larger than the pocket held
  at the time. Awaiting the user's answer.
- **Verified:**
  - 481 tests (28 new), three clean full runs. Lint 0 errors.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build, seeded with October over in Eating
    out (€40) and in Other, which has no amount (€25):
    - October's review: "−€40.00 overspent · Leaves it €40.00 in debt", and Other as
      "Budget €0.00 · spent €25.00".
    - November: "€750.00 left", "€185.00 of €935.00 spent", "Debt to repay −€65.00", €47.81 a day.
      Eating out "€20.00 left · €40.00 of €60.00 · −€40.00 debt". Other "Over by €35.00".
    - October (closed), December and September (no budget, grey rows) show plain figures.
    - Pay off from Unallocated: form prefilled; November back to €975 and Eating out to €60 left.
    - Other given €50: the review says "Pays off its €25.00 debt". After closing November early it
      shows €815 of €1,000, no debt line, saved surplus €1,200.
    - Widget at 2×1, 2×2, 3×2 and 4×2; Latvian; dark mode with font scale 1.5.
  - R8 release build with a throwaway key, data restored from a backup made in the debug build:
    Overview, Surplus, Pay off, month review and the widget ("Other over by €10.00", "Debt €40.00"),
    no crash.
- **Not verified:** a real phone, TalkBack, landscape and tablets.

## Surplus chart up to now, paying from all surplus, one-off note (2026-11-19)

- **Asked for:**
  1. The surplus/debt chart always visible, with the open current month as it stands now, like the
     spending chart.
  2. A way to repay all of a category's debt from the current surplus (or all the surplus, if that
     is less), with adding surplus to a category that isn't in debt just as easy.
  3. A setting for a short text shown right under "Amount" when adding a one-off boost.
- **Q45–Q49** (all the recommended options):
  - **Q45 Current month in the surplus chart:** shown as if it were closed now, lighter like any
    unclosed month. Replaces Q41. (Asked for directly, not offered as a choice.)
  - **Q46 Add surplus without debt:** moves money into the category's pocket, like Pay off. Not a
    boost: this month's figures don't change, the money is set aside for the category.
  - **Q47 Where the money comes from:** "All saved surplus", a new source in Move surplus.
    Unallocated gives first (it belongs to no category), then the category pockets, fullest first.
  - **Q48 Where the action is:** on the Surplus tab's rows and on a category's spending (Overview →
    category).
  - **Q49 The note in backups:** yes. Backup format 3.
- **The chart:**
  - `SurplusHistory.months` no longer skips the open current month: its closing part is
    `closingEffect(summary)`, plus its boosts and one-offs. Debt isn't taken off: it is a pocket below
    zero, already in the running total, and `closingEffect` reads `remaining`, which ignores debt. The
    `currentMonth` parameter went with the skip.
  - `MonthSurplus.runningTotal` is never null now (`Money`, not `Money?`).
  - `observeMonthSummaries` always includes the current month and starts at the first month with
    spending *or a close*, so a closed month before the first expense has its own bar instead of
    being folded into the starting total. With no expenses at all there is still the current month.
  - The screen always draws the surplus chart. With no spending anywhere, the spending section shows
    the old "No spending logged yet" text in place of its chart.
  - Strings `history_surplus_pending` and `history_surplus_empty` are gone. The current month reads
    "Not closed yet: closing it now would add …", under its "(so far)" title.
  - Mid-month the current bar is mostly budget not spent yet. That is what was asked for; the lighter
    fill and the words say it isn't final.
- **Paying from all surplus:**
  - `SurplusDraw` (domain): the sources (pockets above zero other than the destination, in order),
    what they hold, and the plan for an amount. Ties go by category id, so the plan is stable.
  - `SurplusOperations.transferFromAll` builds one linked out/in pair per pocket that gives, all with
    the same time and note. `SurplusRepository.transferFromAll` writes them in one transaction. So the
    history shows one "Moved from …" row per pocket.
  - Move surplus: `MoveForm.fromAll`, saved in `SavedStateHandle`. The "All saved surplus · €X" chip
    leads the source chips while at least two pockets have surplus; X leaves out the chosen
    destination's own. While it is chosen and the amount can be moved, a line under the amount says
    "Taken from: Unallocated €30.00 · Groceries €10.00" (no Latvian case endings needed).
  - The route's `to` now preselects any valid destination, not only a pocket in debt. With `to`, the
    source is all the saved surplus when two or more other pockets have some, otherwise the one that
    has. A pocket in debt gets min(debt, what the source holds); otherwise the amount is left empty.
    The general Move button is unchanged.
  - Surplus tab: "Add surplus" on a category row not in debt, not archived and not Unallocated.
    Pay off and Add surplus show only while some *other* pocket has surplus.
  - Category screen: in a drill-down from the Overview, for the current month, a line under the
    filters: "Debt to repay: €40.00 · Pay off" or "Saved for this category: €50.00 · Add surplus".
    Hidden when there is nothing saved, nothing owed and nothing to add. An archived category can be
    paid off but not added to, as in Move surplus. Not on the Spending tab.
  - Reopening: moving money out of a pocket that a close credited makes reopening that month
    refused, as for any move. Drawing from several pockets can do that to more months at once. The
    open question on the reopen rule (below) is unchanged.
- **The one-off note:**
  - `SettingsRepository.oneOffNote` / `setOneOffNote`: trimmed, capped at 300 characters, blank
    removes it. DataStore key `one_off_note`.
  - Settings: a "One-off boosts" section with "Note on the one-off boost form"; a dialog edits it,
    with a character count, and saving it empty clears it.
  - The one-off boost screen shows it right under the amount field (4 dp, not the form's 16), in
    `onSurfaceVariant`. The Boost and Move screens share `AmountWithAll` but don't show it.
  - Backup format 3: `BackupSettings.oneOffNote`, default null. Version 1 and 2 files still read; a
    restore of one clears the note, as a restore replaces everything. Undo restore brings it back
    through the safety copy. An older app refuses a version 3 file (TOO_NEW), as before for 2.
  - *Deviation from the plan:* the validator doesn't cap the note's length; `setOneOffNote` cuts a
    longer one instead of refusing the whole backup.
- **Baseline Profiles:** not regenerated. Rules edited by hand from `javap`: `TransactionsActions`
  and `TransactionsScreen` (one more lambda), `SettingsRepository` (`getOneOffNote`, its key
  accessor, and the map classes, since `lastRestoreAt`'s map is now `$map$4`). Lambda numbering
  inside `ReadyList` may have shifted; those rules weren't redone. The other changed classes aren't
  in the profiles.
- **Test flake fixed along the way:** `OverviewViewModelTest` hit "Dispatchers.Main is used
  concurrently with setting it" once. That is the race described under "Spending by month". Its
  ViewModels now use `clearedAfterTest()`. Five runs of the class after that were clean.
- **Verified:**
  - 512 tests (31 new). Four full runs:
    - Run 1: the Overview flake above, before the fix.
    - Runs 2 and 3: clean.
    - Run 4, after the fix: `WidgetStateFlowTest` €0.50 off once. This is the pre-existing flake
      from "Spending by month"; it passed 8 of 8 runs on its own. Still not looked into.
  - Lint: 0 errors.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build:
    - **No expenses at all:** the surplus chart shows November with a total of €0.00.
    - **Seed:** a backup in format 3, written by a throwaway Robolectric test with the clock at
      2026-11-19 and restored through Settings and Downloads. Aug–Oct closed against an €800 budget;
      Eating out owes €180; €285 saved over four pockets.
    - **Chart:** Aug +€150, Sep −€45, Oct nothing. November is lighter at +€560 ("would add"), and
      the total runs to €665 = the ledger's €105 + €560.
    - **Pay off on the Surplus tab:** "All saved surplus · €285.00" was preselected with €180.00, and
      the draw line read "Unallocated €150.00 · Fun €30.00". After moving, Eating out is at €0.00,
      Fun at €80.00 and Unallocated at €0.00. The history has one pair per pocket, and the Overview
      lost its debt line (€560.00 left).
    - **Add surplus on Groceries:** the amount is empty; "All" fills €95.00 (its own €10 left out),
      drawn from Fun and Transport.
    - **Category screen:** "Saved for this category: €10.00 · Add surplus" on November only, not on
      October. Pay off from Eating out's screen works and returns to the screen, now at €0.00.
    - **The note:** restored from the backup, shown right under Amount, and cleared through the
      dialog, after which nothing is shown.
    - Latvian, dark mode and font scale 1.5 all hold up; the long "All" chip wraps.
  - R8 release build with a throwaway key: the seed restored, and the chart, Pay off from all, the
    category line and the note all work, with nothing in the crash log.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

## Budget burn-down, and whether spending can be forecast (2026-11-19)

- **Asked for:**
  1. A chart of the budget during the current month, burning down from the starting budget and
     jumping up whenever a boost is added.
  2. A look at whether trend lines can forecast spending, from the trends over all months and how
     spending changes through the year. Only the write-up below; nothing of it is built.
- **Q50–Q53** (all the recommended options, except Q53, which the user widened):
  - **Q50 Where:** at the top of the charts screen. It opens on the current month and follows any
    month tapped in the two charts below, so past months have one too.
  - **Q51 Guide line:** a dashed even-pace guide that rises with each boost.
    *Amended on 2026-12-12 by Q66:* and with each pay-off, by its whole amount.
  - **Q52 One-off boosts:** no jump. They change no budget figure (Q29), so the line rises only
    when the money is used for a boost, and its end always matches the Overview's "left".
    *Amended on 2026-12-11 by Q60:* still no jump, but each one-off is marked on the day it was
    added and named under the chart.
  - **Q53 Forecasts, if feasible:** on all three charts. That means the rest of the month on the
    burn-down, future months on the spending chart, and future months on the surplus/debt chart.
    (The user added the surplus/debt chart to the two options offered.)
- **The figures** (`BurnDownCalculator.of`, pure domain):
  - **Start:** what the month could spend before its first day. That is the base budget (a closed
    month's from its snapshot) and the boosts added before the 1st, less debt. Debt comes off only
    where Q43 takes it out: the open month under way that has a budget (`withDebt`, as on the
    Overview). It is worked out as `overallAvailable` less the boosts added during the month, so
    the last day always ends at `overallLeft`.
  - **Boosts:** an active boost lifts the line on the day it was added (`createdAt` in the clock's
    zone).
    - One dated after the last day shown (only after a clock change) counts on that day.
    - Released boosts are left out, as `MonthSummary` leaves them out. A boost released mid-month
      therefore leaves no trace on the line, rather than a rise and a fall.
  - **Days:** day 1 to today in the month under way, the whole month in a past one. Spending dated
    after today counts on today, as the daily amount counts it (Q34).
  - **Guide:** `available(d) − expectedSpend(available(d), d, N)`.
    - The half-up rounding is now `PaceCalculator.expectedSpend`, shared with `pace`, so on today
      the guide is the Overview's pace guide as an amount left, to the cent. "Above the line" and
      the Overview's status agree, apart from Watch's 10% margin. *Since Q57, only without debt.*
    - A boost raises it by boost × (N − d) / N, and it still reaches zero at the month's end.
    - With debt as large as the budget there is nothing to spend evenly, so it stays at the start.
      *Superseded on 2026-12-08 by Q57:* with debt it spends the budget before debt.
  - **No budget** (`overallEffective` not positive, as for the pace guide): no chart, the words "No
    budget set" in its place.
- **Limits, not changed:**
  - A budget edited mid-month isn't dated (a config is updated in place), so the base applies from
    day 1.
  - The debt is today's. A payoff made mid-month moves the whole line instead of showing as a step.
    *Superseded on 2026-12-12 by Q66:* a pay-off steps the line up on its day, as a boost does, and
    the start names the debt from before it.
  - The breakdown at the bottom of the screen still measures the month against its budget before
    debt, as the spending chart's dashed line does (Q37). With debt in the month under way its
    "left" is therefore larger than the burn-down's. The burn-down names the debt in its first
    line ("Started with €780.00, after €120.00 of debt").
- **Marks** (dataviz):
  - The line is 2 dp in `onSurface`, ending in a ringed dot. Below zero it is drawn in
    `ChartColors.negative`, clipped at the zero line, and the words say "Over by …" with an icon.
  - Each boost is a 3 dp rise in `ChartColors.positive` with a ringed dot at its top.
  - The guide is 1.5 dp dashed in `onSurfaceVariant`. On this screen dashes already mean "budget".
  - Grid, zero line, y-axis labels and their width are shared with the month charts, so all three
    plots start at the same x.
  - The plot is 180 dp high, full width, with no sideways scroll. Day labels are 1, 8, 15, 22 and
    29 under the middle of their day.
  - *Since Q66 (2026-12-12) a pay-off is drawn the same way, and the key names what the rises are.*
  - The key shows "Boost added" only with a boost, and "Over budget" only once the line goes below
    zero.
- **Words:**
  - Under the chart: the start (with the debt, if any), "Boosts +€60.00" on a line of its own, then
    "€320.00 left" or "Over by €20.00".
  - In the month under way, also "At an even pace, €308.00 would be left by today".
  - The chart is one TalkBack node with all of that in one sentence.
- **Found on the emulator and fixed:**
  - Tapping a month without a budget collapsed the section, so the spending chart jumped about
    400 px up under the finger that tapped it.
    - The fix: the no-budget placeholder is as tall as the plot. The section also never shrinks
      once shown (`heightIn(min)` from its tallest height so far).
    - A test checks that the "Spending" heading doesn't move.
  - "Boosts +€60.00" wrapped between "+" and the amount, so it is now a line of its own.
  - `LocalDate.ofInstant` needs API 34 (lint, minSdk 28). Replaced by
    `atZone(zone).toLocalDate()`.
- **Code:**
  - `domain/calculation/BurnDown.kt`: `BurnDown`, `BurnDownDay`, `BurnDownCalculator`.
    `PaceCalculator.expectedSpend` was extracted; `Pace` itself is unchanged.
  - `ExpenseDao.observeAllDailySpending` and `ExpenseRepository.dailySpending`: a read-only query,
    no schema change.
    - *Deviation from the plan,* which was to read `observeDailySpending(month)` for the selected
      month. One query for every day lets the chart flow work out every month's burn-down at once,
      off the main thread. The selection then just picks one, with no second subscription and no
      race between the selection and a per-month flow.
    - It is a point a day; 36 months is about 1,100 points. The forecast needs the same rows.
  - `SpendingHistoryViewModel` also takes `ExpenseRepository` and reads `surplus.boosts`. Nested
    `combine`s keep it at five flows. Balances come from `SurplusLedger.merged` as on the Overview.
    `Ready.burnDown` is the selected month's.
  - `ui/history/BurnDownChart.kt`: the chart, `NoBurnDown`, `burnDownScale`, and the sentences.
    `YAxisLabels` and `drawGrid` were pulled out of `MonthChartFrame`, which uses them unchanged.
  - Nine new strings, with Latvian, join the translation awaiting the user's read:
    - "Atlikušais budžets"
    - "Sākumā: … (pēc parāda …)"
    - "Papildinājumi: …"
    - "Tērējot vienmērīgi, līdz šodienai paliktu …"
    - "Atlikums"
    - "Tempa orientieris"
    - "Papildinājums"
  - Baseline Profiles: the history screen isn't in them; no edit.
- **Verified:**
  - 533 tests (21 new): `BurnDownTest` 12, `SpendingHistoryViewModelTest` +4,
    `SpendingHistoryContentTest` +5. Two existing content tests changed: the month title now shows
    twice (heading matched with `isHeading()`), and the budget key moved below the fold (scroll to
    it).
  - The full suite ran clean three times before the emulator fixes, and three times after them.
    Lint 0 errors; the two warnings are the existing Gradle and work-runtime version notices.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build. Seed: a backup in format 3,
    written by a temporary Robolectric test with a moving clock, restored through Settings and
    Downloads, then the test deleted.
    - The seed: August with no budget; September closed (€690 of €900); October closed over
      (€920, Eating out €260 of €150, Groceries €470 of €400), which left €120 of debt. November so
      far: €520 spent, a €50 boost on the 10th, a €100 one-off on the 12th and a €10 boost on the
      16th.
    - **November:** "Started with €780.00, after €120.00 of debt · Boosts +€60.00. €320.00 left.
      At an even pace, €308.00 would be left by today". The Overview says €320.00 left of €840.00
      and pace guide €532.00, and €840 − €532 = €308. The line rises on the 10th and the 16th, and
      not on the 12th. The guide steps up with the boosts and runs on to zero on the 30th.
    - **October:** "Started with €900.00. Over by €20.00", red below zero on the last days, with the
      "Over budget" key.
    - **August:** "No budget set". The "Spending" heading stays at the same y as with November
      selected.
    - Dark mode, Latvian and font scale 1.5 all hold up; nothing is cut off.
  - R8 release build with a throwaway key: the seed restored from Downloads, and November, October
    and August all match the debug build, with nothing in the crash log.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

### Forecasting: what is feasible (written up, not built)

- **Verdict:** feasible with no new dependency and no change to the database or the backup format.
  It would all be pure Kotlin in a new `domain/forecast`, unit-tested on made-up series.
  - The data is there. Monthly totals per category come from `observeMonthlySpending`; per-day
    totals for every month from `observeAllDailySpending`, added above.
- **The limit is history, not code.** The app has been in use since October 2026.
  - A yearly pattern (December higher, summer lower, …) needs at least 12 finished months before it
    can say anything.
  - About 24 are needed before one odd month stops deciding it.
  - Until then a forecast can only be the trend plus how a month usually unfolds, and the chart has
    to say so.
- **Proposed model:**
  1. **Inputs:** finished months' totals from the first month with spending. The month under way is
     left out of the fitting.
  2. **Yearly pattern:** each month's total ÷ the average of the 12 months around it, averaged per
     calendar month.
     - Shrunk towards 1 by n / (n + 2), where n is how many times that calendar month has been seen.
     - Normalised to average 1.
     - Used only from 12 finished months.
  3. **Trend:** a robust (Theil–Sen) slope over the last ≤24 months, with the pattern taken out. It
     is damped going forward (×0.9 a month), so it flattens instead of running away.
  4. **Within a month:** the usual share of a month's total spent by each point in it, taken as a
     fraction of the month so 28–31 days compare, as the median over finished months.
     - The projected month end is spent so far + the expected month total × (1 − the usual share
       by today).
     - That copes with rent on the 1st, and it leans on what was actually spent as the month goes
       on.
  5. **Range:** an 80% band from the spread of past errors (MAD-based), wider the further ahead.
  6. **Minimums:**

     | Finished months | Forecast shown |
     |---|---|
     | fewer than 3 | none |
     | 3–11 | trend only, and said so |
     | 12 or more | with the yearly pattern |
- **Per chart:**
  - **Burn-down:**
    - A dotted line from today to the month's end (dashes already mean budget), with a shaded band.
    - It ends at "likely €X left" or "likely over by €X".
  - **Spending by month:**
    - Outlined, unfilled bars for the coming months, with a range whisker.
    - The current "(so far)" bar gets an outlined extension up to its projected total.
    - The total only: eight stacked category bands, each uncertain, would mislead.
  - **Surplus/debt:**
    - A coming month's projected result is its planned budget (from configs via `BudgetResolver`:
      the overall amount or the categories' sum, whichever is higher) less its forecast spending,
      plus one-offs already added for it.
    - Its bars are lighter and outlined, and the total line continues dotted.
    - This needs `observeMonthSummaries` to run past the current month.
- **To settle before building it** (Q54+): answered the same day, below.

## Spending forecasts (2026-11-19)

- **Asked for:** the forecasts from the write-up above, on all three charts (Q53).
- **Q54–Q56:**
  - **Q54 How far ahead:** a fixed 12 months after the current one. The write-up had recommended
    the year's end.
  - **Q55 The current month in the surplus chart:**
    - The bar stays "if closed now" (Q45).
    - A tick marks where the month will likely end.
    - The dotted forecast of the total runs on from the tick, so this month's still-unspent budget
      isn't counted as saved.
  - **Q56 Per category:** built so the user can see it before deciding whether it's too confusing.
    - Forecast months are stacked by band like real months, with a whisker for the total's likely
      range.
    - Highlighting a band shows its own range instead.
    - The write-up had recommended against this.
- **The model** (`domain/forecast/SpendingForecast.kt`, constants in `ForecastRules`), as in the
  write-up, with these differences:
  - **Tiers per series:**

    | Months | Forecast |
    |---|---|
    | fewer than 3 | flat at the mean |
    | 3–5 | flat at the median |
    | 6–11 | damped Theil–Sen trend |
    | 12 or more | trend × yearly pattern |

    *Deviation:* the write-up had a trend from 3 months. A slope from 3–5 points swings too far.
  - **Series:** every category is a series of its own, from its first month with spending. Later
    months without spending count as zero.
  - **Which categories count:** only those active in the month being forecast
    (`CategoryRef.isActiveIn`), so archived and deleted ones drop out after their archive month.
  - **Yearly pattern shrink:** n/(n+1), so one year of history gives half the pattern and two years
    two thirds. The write-up said n/(n+2).
  - **Any group** (a band, the folded band, the total):
    - Its expected amount is the members' amounts, each rounded, added up, so groups add up to the
      cent.
    - Its range comes from the spread of the *sum* of the members' past errors, so a total is less
      uncertain than its parts added up.
    - The band is ±1.2816·σ·(1 + 0.05·(h − 1)) with σ = 1.4826·MAD, and never goes below zero.
  - **The month under way** (`MonthEnd`):
    - Its rest is the h = 1 total × (1 − p(today)), where p is the median share of a month spent by
      that fraction of it, over the last ≤24 finished months.
    - With fewer than 3 such months it falls back to an even month.
    - Spending dated after today is already in "so far".
    - Found on the way: when every month so far was spent on the 3rd, nothing more is expected
      after the 15th. That is right, and a ViewModel test now checks it.
- **Surplus** (`domain/forecast/SurplusForecast.kt`):
  - **A coming month:** its plan (`categoryBaseTotal` + `unallocatedBase`) less the likely
    spending, plus one-offs already added for it. Boosts already reserved for it come back in its
    closing, so they cancel out.
  - **Without a budget,** only its boosts and one-offs count, and with none of those it gives
    nothing, as in `SurplusHistory`.
  - **The tick:** the "closed now" result less the rest of the month. More spending means less
    added, so the range turns round.
- **Data:**
  - `BudgetRepository.observeMonthSummaries(until, planThrough)` adds planned-only months after
    `until`: budgets from configs and reserved boosts, no spending.
    - It is a second parameter because `until` also fixes where the range starts with no data.
    - With nothing logged the range is still just the current month; a test checks this.
  - The ViewModel asks for 12 months ahead and splits real months from planned ones. It runs the
    forecaster in the existing chart flow on `Default`, with `expenses.dailySpending` (added for the
    burn-down) for the profile.
  - No new query, no schema or backup change.
- **The charts:**
  - **Forecast marks:**
    - Forecasts are hatched: the colour at 25%, with 1 dp diagonal lines 6 dp apart, on one grid so
      neighbouring marks line up.
    - Ranges are whiskers in `onSurface`.
    - Forecast lines are dotted, because dashes stay "budget".
    - The helpers (`drawHatched`, `drawWhisker`, `forecastDots`) are next to `drawGrid` in
      `MonthChartFrame.kt`.
  - **Spending:**
    - 12 hatched stacks after the current month, ordered like real months, with no ribbons into
      them.
    - The planned budget's dashes, a total whisker, or the highlighted band's whisker on its
      segment.
    - The month under way gets one neutral (grey) hatched extension up to its likely end, with the
      total's whisker. It is total only, so real and forecast bands don't mix in one bar, and the
      whisker gives way to a highlight like the others.
  - **Surplus:**
    - Hatched bars with whiskers.
    - The tick on the current bar.
    - A hollow dot under the current total, and a dotted line through hollow dots onward.
  - **Burn-down** (current month only): a dotted path from today with a shaded band, ending in a
    hollow dot. The words are:
    - "Likely €X left at the month's end" or "Likely over by …", in red.
    - "Likely range: -€40.00 to €280.00 left", or "Likely range: over by €20.00 to €90.00" when all
      of it is over.
  - **Scroll:** the screen opens with the current month and 3 forecast months in view
    (`OpenOnCurrentMonth`), instead of at the far end, which would now be the last forecast month.
    A restored screen keeps its place.
- **Decided along the way:**
  - **Forecast months are selectable.** Their breakdown lists:
    - "Likely €X of €Y spent" and its range
    - what the month would do to the surplus, and the likely total after it
    - the basis
    - each band, largest first, with its own range, and the highlight works as for real months
  - **The burn-down for a forecast month** says "Hasn't started yet", at the same height.
  - **The current month's breakdown** adds "Likely €X spent by the month's end" and "At the
    month's end it would likely add …". TalkBack gets the same.
  - **The basis under the Spending heading:** "Forecast from a typical month so far / the trend so
    far / the trend and the time of year".
  - **Without enough history:** "Forecasts start once 3 months are finished (1 so far)", a plural
    resource (lint asked for one).
  - A range with no spread (a rent that never changes) isn't printed.
- **Code:**
  - New: `domain/forecast/SpendingForecast.kt`, `ForecastStacks.kt`, `SurplusForecast.kt`.
  - `BurnDown.projection` and `withProjection`.
  - `ChartForecast` in the ViewModel, and `Ready.chartMonths`.
  - `monthTitle` gives "(forecast)" after the current month.
  - `spendingScale` and `surplusScale` take the forecast.
  - 22 new strings and one plural, with Latvian, join the translation awaiting the user's read:
    "prognoze", "Iespējamais diapazons", "Paredzams: iztērēti … no …", "Mēneša beigās,
    visticamāk, …", "Vēl nav sācies".
  - Baseline Profiles: not on the start-up path; no edit.
- **Verified:**
  - 556 tests (23 new):
    - `SpendingForecastTest` 11
    - `SurplusForecastTest` 3
    - `MonthSummariesTest` +2
    - `SpendingHistoryViewModelTest` +2
    - `SpendingHistoryContentTest` +5
  - The full suite ran three times clean. Lint 0 errors; the two warnings are the old version
    notices.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build. Seed: 26 months from Oct 2024,
    written by a temporary Robolectric test (deleted afterwards), restored through Downloads. It
    has:
    - rent on the 1st
    - groceries rising, high in December and lower in summer
    - a noisy Eating out, and Fun high in summer
    - a Gym archived from June 2026, and a Pet new in September 2026
    - a budget raise planned for March 2027
  - **Checked on the emulator:**
    - It opens on November with December–February beside it.
    - The stacks are hatched in the category colours.
    - The Gym is gone from the forecast, and the Pet is flat at its mean.
    - December is €1,594.87 (€1,547.79 to €1,641.95) against €1,500.
    - March's budget line moves up to €1,600.
    - Highlighting Groceries puts its own whisker on its segment in each month.
    - December's breakdown lists each band with its range; Rent has none.
    - The surplus tick is at +€162.22 on a "closed now" bar of +€380.12, and the dotted total runs
      on from there.
    - The burn-down says "Likely over by €174.50 at the month's end".
    - Dark mode, Latvian and font scale 1.5 hold up, and the selection and scroll survived the
      language change.
  - **Second seed**, one finished month: no forecast marks, and "Forecasts start once 3 months are
    finished (1 so far)".
  - **R8 release** with a throwaway key: the same figures, and nothing in the crash log.
- **Seen, not changed:**
  - The surplus chart's axis runs to −€2,000 for a −€95 bar. That is `ChartScale`'s 4-step rule,
    already the case before.
  - Next to a €4,000 running total the monthly bars are small. That comes from the seed, not the
    forecast.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.
- **Your data:** forecasts need 3 finished months with spending, so on your phone they appear from
  about February 2027 if spending started in October 2026. The seed backup above can be restored to
  look at them now, and Undo restore brings your data back.

## Code cleanup (2026-11-19)

- **Asked for:** a critical review of the codebase that removes comments adding no information,
  and removes or simplifies code where that makes sense. No behaviour was to change.
- **What the review found:**
  - The comments were mostly worth keeping: they explain *why* (gesture workarounds, accessibility,
    the Q-numbered decisions, R8 and platform quirks). There were no TODOs. The only commented-out
    code was the Android Studio template in the theme files.
  - Most of the gain was in dead code and duplication.
- **Removed: code only tests used** (the tests now use what the app uses):
  - `ExpenseLine`, `spendingByCategory` and `Expense.toLine()`: a Phase 1 aggregation that SQL has
    long done. Its 3 test cases went with it; the repository tests already cover month boundaries
    by local date.
  - `SurplusRepository.previewClose`: its KDoc said "for the review screen", but only a test called
    it. That test now uses `closingEffect`.
  - `MonthFinalizer.preview`: a second name for `closingEffect`.
  - `MonthSummary.overallRemaining` and `spentRatio`: the screens use `overallLeft` and their own
    ratio.
  - `SpendingForecast.estimates`.
- **Theme:**
  - `Color.kt` is gone; its six fallback colours (below Android 12) are inline in `Theme.kt`.
  - The template's commented-out styles and colours went, along with "Dynamic color is available
    on Android 12+".
  - `BudzetsTheme` lost its `dynamicColor` parameter, which nothing passed: it was always on.
  - `Typography` keeps its `bodyLarge` override. Switching to M3's default would quietly change
    the line-height style.
- **Repeated code, now shared:**
  - **`SelectedMonth`** (`ui/components/MonthStates.kt`): the month a pager screen shows. The
    Overview, Budgets and Spending ViewModels each had the same saved-state code for it, and they now
    delegate.
    - The saved key stays `month`, which is also `CategorySpendingRoute`'s argument name; the KDoc
      says so.
    - Previous and next still store the month explicitly, even the current one, as before. A first
      version routed them through `select`, which stores the current month as null; that was caught
      and undone, since it would have changed behaviour across a month's end.
  - **`MonthStates.following`:** the "keep the previous month until the new one loads" state,
    written out in the same three ViewModels.
  - **`ErrorState`** (`ui/components`): the "Couldn't load" screen, in 7 places, 4 of them with
    Retry.
  - **`WarningText`** (`ui/components`): text in red behind a warning icon, in 5 places. Its KDoc
    carries the "in words as well as red" reason, so the call sites' copies of that comment went.
  - **`rememberMoneyFormatter`** (`ui/components`): the remembered `MoneyFormatter`, built by hand
    in 12 places. Two screens had kept a `locale` they no longer needed; those lines went too.
  - **`CreationExtras.container`** (`BudzetsApplication.kt`): the application lookup in the 12
    ViewModel factories.
  - **`AmountError.showsWhileTyping`** (`ui/components/FormParts.kt`): which amount errors show
    before saving is tried. The rule was written out 5 times.
- **Charts:**
  - `PlotGeometry.barPath` and `barFromZero` replace four hand-built rounded-rect paths.
    `SpendingChart` now builds real and forecast segments in one list.
  - `polyline`, `drawRingedDot` and `budgetDashes` (next to `forecastDots` in `MonthChartFrame.kt`)
    replace repeated path-building, ringed-dot and dash code across the three charts.
  - `LineKey` replaces 7 hand-drawn legend marks. `LegendKey(besideChips = true)` replaces the
    chip-height boxes.
  - `BandRow` is shared by the real and forecast breakdowns.
  - The burn-down's day-label height is measured in one place.
- **Small fixes:**
  - A KDoc in `BudzetsApp.kt` ("Switches tabs keeping one copy of each tab…") had been left on
    `ICONS_ONLY_FONT_SCALE`; it is back on `navigateTopLevel`.
  - `Ledger` sums with `sumMoney()` instead of three hand-written folds.
  - `summarize` builds its key set the way `summarizeClosed` does.
  - `BudgetPlanning.categoryPlansExceedOverall` reuses `categoryTotal`.
  - Unused imports went, 3 of them already there before this change.
  - In the tests: the compiler's unnecessary `!!` and redundant-cast warnings are gone, and
    `Fixtures.ok()`/`err()` throw instead of `fail(...) as Nothing`.
- **Kept on purpose:**
  - `SMALL` in the widget: the widget tests use it as the small size. The first scan wrongly listed
    it as unreferenced.
  - The repeated SQL fragments in `Daos.kt`: Room annotations read best as plain SQL.
  - The four form ViewModels as they are: a base class would tie four screens together.
  - The two empty-state cards (Overview, Budgets): they differ in buttons and footer.
  - The deprecated Compose test rules and Robolectric alarm API (compiler warnings in the tests):
    moving to the v2 rules changes how test coroutines are dispatched, so it's a migration of its
    own, not a cleanup.
- **Gotcha:** this build reports no unused local variables. Two now-unused `locale` lines only
  showed up through a script.
- **Size:** the app code went from 14,218 to 14,054 lines (164 fewer, the three new small files
  included), and the tests from 10,906 to 10,862.
- **Baseline Profiles:** regenerated on the emulator (`generateBaselineProfile`, API 37,
  `-read-only`), because start-up classes moved (`SelectedMonth`, `MonthStates.following`, the
  factories).
  - The rules went from 23,904 to 26,681: library rules 21,759 → 24,262, the app's own 2,145 →
    2,419.
  - The profiles were last generated on 2026-10-31 and only hand-edited since. The growth is the
    library updates and Overview code added since then. The charts screen isn't on the journey, so
    it has none.
  - No obfuscated names. The new start-up classes are in.
- **Verified:**
  - 553 tests: the three `spendingByCategory` cases went, and every other test passes unchanged
    or as adjusted.
  - Lint 0 errors; the two warnings are the old version notices. The main code compiles with no
    warnings; the tests have only the deprecations listed above.
  - Six full runs: five clean. One failed in `BudgetFlowTest` with "Compose did not get idle after
    60 SECONDS"; that class then passed 8 runs in a row on its own.
  - For comparison, `main` (before this change) in six full runs failed twice: once in
    `TransactionsViewModelTest` (details overwritten) and once with the known €0.50
    `WidgetStateFlowTest` flake. Load-related flakes predate this change, but the `BudgetFlowTest`
    one hasn't been seen on `main` yet.
  - Emulator `Medium_Phone_API_37.0`, `-read-only`, debug build, with the two-year forecast seed:
    - The Overview's previous, next, Go to current month and swipe all work.
    - October's "Over by €31.68" row draws as before.
    - The Budgets and Spending pagers swipe.
    - The charts screen shows the same figures and the same pictures as before the cleanup
      (November €43.40 left, likely over by €174.50; December €1,594.87, €1,547.79 to €1,641.95),
      and highlighting and the forecast breakdown work.
  - R8 release with a throwaway key and the regenerated profiles: the same figures on the same
    screens, and nothing in the crash log.
  - The widget wasn't re-added: none of its code changed.

## Widget drawn without a session (2026-11-19)

- **Asked for:** look for code that drains the battery or uses more compute than it should.
- **Already fine (re-checked, no change):**
  - Nothing polls, and there are no infinite animations. The only timer is the non-waking midnight
    alarm.
  - Screens stop their queries 5 s after they're left, and their state is built on
    `Dispatchers.Default`.
  - The charts cache their paths in `drawWithCache`, and the scroll moves a layer, so scrolling
    doesn't rebuild them.
  - The forecast and burn-down maths are tiny: Theil–Sen fits at most 276 pairs per category.
  - Glance already keeps WorkManager's `RescheduleReceiver` enabled with a 10-year placeholder job
    (`sessionWorkerKeepEnabled`, b/119920965), so there is no endless widget update loop.
- **Findings, in order of cost:**
  1. **Every refresh the app started ran a Glance session.** That covered each save, midnight, a
     language or time zone change, and the start-up refresh after a lost alarm. A session is a
     WorkManager job held open 45 s, with JobScheduler's wake lock. "Widget pace and power" judged
     this unavoidable because the timeout is `@RestrictTo`. However, Glance 1.2.0's public
     `GlanceAppWidget.compose(context, id, options)` (`AppWidgetComposer.kt`) composes once in the
     process and returns `RemoteViews`, with no worker. This supersedes "Not changed: Session
     length" in that section.
  2. **A live session drew twice per write.** The refresher's `updateAll` sends `UpdateGlanceState`.
     `AppWidgetSession.glanceState` uses `neverEqualPolicy()`, so the event recomposed and pushed
     an identical widget again, and added up to 5 s to the session. The session's own flows had
     already drawn the change.
  3. **Each composition ran every widget query twice.** `states.first()` was followed by
     `collectAsState(initial)`, which subscribed again: about 10 queries, including a read of the
     whole ledger.
  4. **The widget reads Glance state it doesn't keep.** Glance's default
     `PreferencesGlanceStateDefinition` read a DataStore file for each widget on every
     composition.
- **Changes:**
  - **`WidgetRefresher.refreshAll`** keeps its signature and callers. It arms the alarm, then draws
    each widget under a `Mutex`, since `compose` must not run twice at once for one ID:
    - `BudzetsWidget().compose(context, glanceId, options = getAppWidgetOptions(id))`, then
      `updateAppWidget`.
    - It runs on `Dispatchers.Main`, as Glance's `SessionWorker` does.
    - The options are passed because `compose` otherwise uses an empty `Bundle`, and
      `AppWidgetSession` loads the real options only when they are null. Without them, only the
      smallest layout is drawn.
    - It gives up after 5 s (`DRAW_TIMEOUT_MILLIS`), because `compose` has no timeout of its own and
      would wait forever if translation failed. On a timeout or an error it falls back to
      `update(context, glanceId)`, which is the old session.
    - An ID that is no longer bound is skipped.
  - **`BudzetsWidget.provideGlance`** does one `stateIn` in a `coroutineScope`. The first state
    still loads before the first frame.
  - **`stateDefinition = null`.** Glance's own sessions and `languageChanges` are unchanged.
  - **Sessions now start only for Glance's own events.** On API 37 those were:
    - a widget added
    - a resize
    - an app update
    - opening an app that was force-stopped (Android sends `APPWIDGET_UPDATE` when the package
      starts again)
    - a dark mode or font scale change (`APPWIDGET_UPDATE` and `APPWIDGET_UPDATE_OPTIONS`)
  - **Baseline Profiles:** both files gained `WidgetRefresher$Companion;->widgetIds`, which
    `hasWidgets` now calls at start-up. Nothing that was profiled changed signature.
- **Measured:**
  - **Setup:** `benchmarkRelease` (R8), AVD `Medium_Phone_API_37.0`, `-read-only`, a 3×2 widget.
    `main` was installed first and this branch over it, with the same data. Jobs are from
    `dumpsys jobscheduler` history, the rest from `dumpsys batterystats` after a reset. Each figure
    is the same scripted save: open the app, add an expense, go home, wait 50 s.

    | One save | `main` | This branch |
    |---|---|---|
    | Widget jobs | 1, 45.4 s | **0** |
    | `*job*` wake lock | recorded | **none** |
    | App kept in the background after leaving | 43.8 s | **0 s** (top, then cached) |
    | App CPU for the whole run | 1.52 s | 1.15 s |

  - **CPU:** one run each, so that row is indicative only. The other three rows are counts.
  - **No job, and the widget correct, in every other refresh:**
    - midnight with the process killed: the alarm started it, the widget went from 11 to 10 days
      left, and the alarm was re-armed for the next night
    - three saves in quick succession: €20.00 to €26.00
    - the app's language switched to Latvian and back
    - a time zone change to Tokyo: re-armed for 00:01 JST, then back to Riga
- **Also checked on the emulator:**
  - **Size after a resize:** after a resize to the small layout (a session, as before), a later save
    drew the small layout through `compose`. So the options follow the widget's real size.
  - **Dark mode at font scale 1.5:** the `compose` draw matched the session's.
  - **Buttons:** tapping the widget opens the app, and + opens Add expense.
  - No crashes in logcat.
- **Tests:**
  - **New:** `WidgetDrawTest` (Robolectric) binds a 250×150 dp widget, seeds an expense and calls
    `refreshAll`. It then checks that the launcher's view shows "€12.34 spent" and the month name,
    and that no JobScheduler job is pending. Glance and Room resume on the main thread, so the
    refresh runs on another thread while the test keeps Robolectric's main looper running.
  - **The test fails when the code is broken on purpose:** always falling back to the session
    leaves no view, and leaving out the options draws only the small layout.
  - **Full suite:** 554 tests ×3, no failures. Lint 0 errors; the 2 warnings are the old version
    notices.
- **Not checked:**
  - Rotation: this launcher's home screen doesn't rotate by default.
  - The number of pushes per save.
  - A session alive at the moment the midnight alarm fires. `compose` ignores live sessions, so
    the README's "keeps yesterday's days left until the next change" should now apply only to the
    alarm's own delay. That wasn't seen on a device, so the README is unchanged.
  - A real phone.
- **Found, not changed:**
  - **WorkManager starts the process on every `TIME_SET`.** Its `RescheduleReceiver` did so when
    the emulator's clock was set. Glance's placeholder job keeps that receiver enabled on `main`
    too. It is the broadcast "Widget pace and power" kept out of our own receiver, because network
    time sync can send it repeatedly.
  - **Glance's own events still cost a 45 s session.** Drawing `onUpdate` in the process as well
    would remove most of them. It would bypass `GlanceAppWidgetReceiver.onUpdate`'s bookkeeping,
    so it is left for the owner to decide.
- **Emulator note:** after `dumpsys battery unplug`, the non-waking midnight alarm was 2.5 min
  overdue and undelivered, with a `battery_saver` policy listed. It fired the moment
  `dumpsys battery reset` ran. Reset the battery before testing alarms.

## Burn-down guide in debt (2026-12-08)

- **Asked for:** the burn-down's pace guide was flat in debt, which made it useless. It should show
  spending at the budget's pace, so the user can tell whether the debt will likely grow or shrink
  by the month's end.
- **Q57** (both recommended options):
  - **When:** whenever the month carries debt, not only once the debt is as large as the budget.
    That keeps one rule, with no jump where debt passes the budget. (With "only from the budget up",
    €950 of debt on €1,000 would still give a nearly flat guide.)
  - **Words:** only the guide's sentence changes, to "over by" below zero. There's no new line on
    where the debt is heading: the chart nets all categories, but closing doesn't (a category under
    budget saves into its own pocket rather than paying another's debt), so such a line could be
    wrong.
  - Supersedes the Q51 note "With debt as large as the budget there is nothing to spend evenly".
- **The rule** (`BurnDown.guide`, signature unchanged): `available(d) − expectedSpend(available(d) +
  debt, d, N)`.
  - `available + debt` is the budget before debt plus the boosts so far, which is positive whenever
    there is a burn-down.
  - Without debt it is the old formula to the cent: it reaches zero at the month's end, and on today
    it is still the Overview's pace guide.
  - With debt it starts where the line starts and ends at −debt, the debt carried in. Ending above
    that point means the debt shrank, below it that it grew, and above zero that it's paid off. A
    boost still raises it by boost × (N − d) / N, and it never goes below −debt.
    *Amended on 2026-12-12 by Q66:* `debt` here is what is still owed on the day. A pay-off raises
    the guide by its whole amount, and the guide ends at the debt still owed, not the debt carried
    in.
- **Deliberately unchanged:** the Overview's pace guide and status, the daily amount and the widget
  still measure against what the month can spend after debt (Q43), so paying the debt off stays
  their target. In debt the chart's guide on today therefore differs from the Overview's pace guide.
- **Code:**
  - `burnDownScale` also takes in the guide's end, which is its lowest point. Otherwise the guide's
    tail ran off the bottom of the plot whenever nothing else went that low.
  - `burnDownGuide` says "At an even pace, it would be over by €X by today" when the guide is below
    zero, as `burnDownLeft` and `burnDownLikely` do. It is still null once the whole month is shown:
    on the last day it would only repeat the debt the start line names. The TalkBack sentence
    follows.
  - New string `burn_down_guide_over`. Its Latvian, "Tērējot vienmērīgi, līdz šodienai būtu
    pārsniegts par …", joins the translation awaiting the user's read.
  - Baseline Profiles: no signature changed and the history screen isn't profiled; no edit.
- **Verified:**
  - 557 tests (3 new), three clean full runs:
    - `BurnDownTest`: the debt-larger-than-budget test rewritten (−€200 → −€700 on the 15th →
      −€1,200), plus partial debt with a boost (ends at −debt, never below it).
    - `SpendingHistoryContentTest`: "over by" in the text and the TalkBack sentence, and the €40-debt
      case's guide.
    - `ChartScaleTest`: the scale reaches the guide's end.
  - Lint 0 errors; the 11 warnings are all version notices (AGP, Gradle and dependencies).
- **Not verified:** the emulator. The change was committed at the user's request before the
  emulator check, so the chart in debt hasn't been seen on a device yet. Nor a real phone or
  TalkBack spoken aloud.

## compileSdk 37.2 (2026-12-08)

- **Why:** the user's dependency bumps (below) brought Compose 1.13.1, and the build failed in
  `checkDebugAarMetadata`: Compose 1.13 requires compileSdk 37.1 or later (`minCompileSdk=37`,
  `minCompileMinorSdk=1`). Compose 1.13.0 requires the same, so any Compose 1.13 needs this.
- **Change:** `compileSdk { version = release(37) { minorApiLevel = 2 } }` in `app` and
  `baselineprofile`, so the two modules stay in step. `targetSdk` stays 37 and `minSdk` stays 28.
  - Platform 37.2 r02 was released 2026-10-28 (the zip's Last-Modified), so it meets the two-week
    rule. AGP downloaded `platforms;android-37.2` on the first build, because the SDK license was
    already accepted.
- **The user's bumps in the same working tree**, with release dates from the POMs' Last-Modified:

  | What | From | To | Released | Two weeks old on |
  |---|---|---|---|---|
  | AGP | 9.5.1 | 9.5.3 | 2026-11-25 | 2026-12-09 |
  | Lifecycle | 2.11.0 | 2.11.1 | 2026-11-19 | met |
  | Kotlin | 2.4.21 | 2.5.0 | 2026-12-02 | 2026-12-16 |
  | Compose BOM | 2026.09.00 | 2026.12.00 (Compose 1.13.1) | 2026-12-02 | 2026-12-16 |
  | Robolectric | 4.18 | 4.18.1 | 2026-11-18 | met |

  - On 2026-12-08, AGP, Kotlin and the BOM were younger than the two-week rule allows.
    BOM 2026.11.01 (Compose 1.13.0, released 2026-11-19) would meet it.
- **`MonthPagerTest` under Compose 1.13:** the two "springs back" tests failed in every run. Their
  drag was 40 px in a single move. Compose UI 1.13 fixed the velocity tracker's minimum sample size
  (`isVelocityTrackerMinSampleSizeFixEnabled` in the release notes), so that move now measures as
  a fling, and the pager went on to May and reported it.
  - A probe showed that a slow 40 px drag (8 moves of 5 px, 50 ms apart) still springs back with
    nothing reported. So the app's spring-back still works; only the test's gesture had become a
    flick.
  - The tests now use that slow drag (`shortSlowDrag`). The app code is unchanged.
  - On a phone, a finger gives many samples, so only very short, very quick flicks should behave
    differently: they now change month, as a flick should. This hasn't been checked on a device.
- **Verified:**
  - `assembleDebug` passes. Lint: 0 errors; its 2 warnings are version notices.
  - Unit tests: 557, with `MonthPagerTest` 9/9. Over 14 full runs, 11 were clean:
    - `MoveAndBoostViewModelTest` › "adding to a pocket that owes nothing … can still be paid off"
      failed in 3 of them: Food, the source, was offered as a destination. It passed 5/5 alone, and
      clean `main` (in a temporary worktree) passed 8 full runs out of 8. So it is probably new with
      the upgrades, but that isn't proven, and it hasn't been looked into.
    - `BudgetsViewModelTest` failed once with "Dispatchers.Main is used concurrently with setting
      it", the known race.
  - New compiler warnings: 10 uses of Material 3's `ListItem` with `headlineContent` (now
    deprecated in favour of a trailing `content` lambda), and an unused `runCatching` result at
    `WidgetRefresh.kt:78`. Left for a separate change.
- **Not verified:** the emulator, a release build, and the Baseline Profiles against Compose 1.13.

## Boosting from a category's spending (2026-12-11)

- **Reported:** the user paid off a category's debt, then used **Add surplus** to cover what the
  category had already overspent this month, and its bar didn't move.
- **Not a calculation bug.** Add surplus only moves money into the category's pocket for later
  (Q46). Only a boost raises the month's budget (`CategorySummary.effective`, which the bar reads).
  - What misled: money moved into a pocket *does* raise the bar while it pays off debt (Q43), and
    stops once the debt is gone.
  - The Move screen's text had stopped saying that it leaves the month's budget alone.
  - The category screen offered Pay off and Add surplus, but no way to boost.
- **Q58–Q59** (the recommended options):
  - **Q58 Covering an overspend:** a **Boost** action on the category screen (Overview → category),
    for this month. It opens Boost with the category chosen and, when the category is over, the
    amount it is over by filled in. Add surplus keeps setting money aside; Q46 stands.
  - **Q59 Where a boost takes from:** all saved surplus, as Pay off does (Q47), with one ordinary
    boost per pocket that gives.
  - **Decided in the approved plan:** for a boost, the category's **own pocket gives first**, then
    Unallocated, then the fullest pockets. That money was set aside for that category, often
    with Add surplus just before. For moves (Q47) the destination is left out, so Unallocated still
    gives first there.
- **No ledger, database or backup change.** "From all" writes several plain `BOOST_RESERVE` entries
  and `Boost` rows, each with one source pocket. So release, close, reopen, backups and the widget
  needed nothing new.
- **Code:**
  - `SurplusDraw.sources` and `plan` take an optional `first` pocket that gives before the rest.
    `available` doesn't need it, since the order doesn't change a total.
  - `SurplusOperations.allocateBoostFromAll` shares its checks (`boostRefusal`) and its record
    building (`boostAllocation`) with `allocateBoost`.
  - `SurplusRepository.allocateBoostFromAll` writes every entry and boost in one transaction.
  - **Boost screen:**
    - `BoostForm.fromAll` is saved in `SavedStateHandle`.
    - `BoostState.Editing` gains `allSurplus` and `draw`.
    - The "All saved surplus · €X" chip leads the source chips while at least two pockets have
      surplus, and "Taken from: …" sits under the amount. Both reuse the Move screen's strings.
    - With a route `categoryId`:
      - The source is all saved surplus when two or more pockets have some, otherwise the one that
        has.
      - In the current month, a category that is over gets its "Over by" amount (from
        `MonthSummaryCalculator.withDebt`, as on the Overview), capped at what's available.
    - Without a category (the Surplus tab's Boost button), only the "All" chip is new.
  - **Category screen:**
    - `CategoryPocket.monthOpen` and `canBoost` are new. A category can be boosted when it's active,
      the month is open, it isn't in debt, and some pocket, its own included, has surplus.
    - The row reads "Raise this month's budget · Boost", under the pocket line, on its own row so
      the two buttons don't share a line at large font sizes.
    - It's hidden while the category is in debt, where Pay off comes first.
    - `onBoost` is wired only for `CategorySpendingRoute`, not on the Spending tab, like
      `onAddSurplus`.
  - **Strings:**
    - New `category_boost_month`.
    - `move_explanation` gained "Otherwise it is kept for later and this month's budget stays as it
      is; a boost is what raises that."
    - The Latvian for both ("Palielināt šī mēneša budžetu"; "Citādi tas tiek uzkrāts vēlākam, un
      šī mēneša budžets nemainās; to palielina papildinājums.") joins the translation awaiting the
      user's read.
- **Behaviour to know:**
  - Boosting from a pocket that a close credited makes reopening that month refused, just as a move
    does. Drawing from several pockets can do that to more months at once. The open question on
    the reopen rule is unchanged.
  - With only the category's own pocket saved, Boost from its screen preselects that pocket.
- **Baseline Profiles:** not regenerated. Four rules in both files were rewritten from `javap`:
  - `TransactionsActions.<init>` and `TransactionsScreen`, which each have one more `Function1`
  - `TransactionsScreen$lambda$14`
  - `ReadyList$lambda$0$0$5` became `$6`, because the new list item shifted the numbering
  - The other `CategoryPocket` and `TransactionsScreenKt` rules still match. The Boost classes and
    `SurplusDraw` aren't profiled.
- **Verified:**
  - 570 tests (13 new), three clean full runs. Lint: 0 errors; its 2 warnings are version notices.
    - `SurplusOperationsTest`: the `first` order, the split, and the refusals.
    - `SurplusRepositoryTest`: the user's case end to end.
      - Food owes €40 and is €30 over. Pay off leaves it €30 over, and Add surplus leaves that
        unchanged.
      - A €30 boost from all takes Food's own €10, then €20 from Unallocated, and leaves €0.00.
      - Releasing one boost returns only its own part.
      - A failure half-way leaves no rows.
    - `MoveAndBoostViewModelTest`: "All" chosen and the over-by amount filled in, capped at what's
      saved, empty when not over or for a later month, the own pocket first, and process death.
    - `TransactionsViewModelTest` / `TransactionsContentTest`: `canBoost` and the row.
    - `SurplusContentTest`: the Boost screen's chip and draw line.
  - **Emulator** `Medium_Phone_API_37.0`, `-read-only`, debug build. Seeded as at 2026-12-11:
    November closed with Groceries owing €50, and €40, €50 and €30 saved in three other pockets.
    A €20 one-off is in Unallocated, and Groceries has spent €460 of €400.
    - Overview: Groceries "Over by €110.00". The category screen shows only "Debt to repay · Pay
      off".
    - **Pay off:** the new Move text shows, taken from Unallocated €20 and Fun €30. Afterwards the
      screen shows "Saved for this category: €0.00 · Add surplus" and "Raise this month's budget ·
      Boost".
    - **Add surplus €10:** the Overview still says "Over by €60.00", which reproduces the report.
    - **Boost:**
      - "All saved surplus · €90.00" is chosen and €60.00 filled in.
      - "Taken from: Groceries €10.00 · Eating out €30.00 · Transport €20.00", previewing
        €400 + €60 = €460.
      - After saving: "€0.00 left", "€460.00 of €460.00 · +€60.00 boost", and the bar is full and
        not red.
      - The Surplus tab lists three boosts, each with its own Release.
    - Latvian, dark mode and font scale 1.5: the new row wraps to two lines and nothing is cut off,
      and the Boost screen's chip wraps.
  - **R8 release build** with a throwaway key, seed restored:
    - Pay off then Boost (taken from Eating out €40 and Transport €20) gives the same Overview.
    - The widget showed €550 of €810. After releasing the €40 boost it showed €770 and saved surplus
      €70.
    - Nothing in the crash log.
  - The `MoveAndBoostViewModelTest` flake noted under "compileSdk 37.2" didn't appear in these
    three runs.
- **Not verified:** a real phone, and TalkBack spoken aloud.

## One-off boosts on the charts (2026-12-11)

- **Reported:** a one-off boost the user added, and didn't use for a boost, showed on none of the
  charts. They want additions to the surplus to show even when no budget is boosted.
- **Why it didn't show:**
  - Burn-down: by design (Q52), since a one-off changes no budget figure (Q29).
  - Spending chart: its budget line counts boosts only (Q37).
  - Surplus chart: a one-off for the month under way *was* in its bar, but only as part of the pale
    "if closed now" bar, so nothing set it apart. Only the breakdown's words named it.
  - A one-off for a later month showed on no chart until forecasts start (3 finished months), and
    the running total left it out.
- **Q60–Q61** (the recommended options):
  - **Q60 Burn-down:** a marker on the day the one-off was added, a key and a line of words. The line
    doesn't move and still ends at the Overview's "left". Amends Q52. Q29 is unchanged.
    - The other options were raising the line like a boost (its end would no longer match the
      Overview, and a later boost from the same money would raise it a second time) and making
      one-offs part of the month's budget (a change to the money model).
  - **Q61 Later months:** without a forecast, the charts run on to the last later month with a one-off
    boost, at most `ForecastRules.HORIZON` (12) months ahead. Its surplus column holds its one-offs
    and any boosts reserved for it, its spending column stays empty, and the running total counts
    it.
  - **Part of the approved plan:** in the surplus chart a month's one-offs are their own solid
    segment, in their own colour, with a key.
    *Superseded in part on 2026-12-12 by Q62:* the segment is lighter until its month is closed.
- **No ledger, database, backup or settings change.** The Overview, the widget and the spending
  chart's budget line are unchanged.
- **The marks:**
  - **Colour:** `ChartColors.oneOff`, the palette's green `#008300` (slot 6, the same value in both
    modes). Picked with the dataviz skill's validator (its Python version; there is no `node` here)
    against `positive` and `negative`, on `#fcfcfb` and `#1a1a19`:
    - Contrast is ≥ 3:1 on both surfaces. Normal-vision ΔE is ≥ 29 against both.
    - Colour-blind ΔE against red is 7.2 (light) and 8.6 (dark). Light is in the 6–8 band, which the
      skill allows with a second cue: the diamond's shape, the 2 dp gap, and the words.
    - Aqua (`#1BAF7A`) was the plan's first pick but did worse: 6.9 / 6.5 against red, and 2.74:1 on
      the light surface.
  - **Burn-down:** a ringed diamond, 10 dp across, on the line at the start of the day it was
    added, below any boost rise that day. A one-off then a boost on the same day therefore reads as
    a diamond at the foot of the rise.
    - A one-off added before the month began goes on day 1, and one dated after the last day shown
      goes on that day, as for boosts. A removed one-off isn't shown, as a released boost isn't.
    - Under the chart, on its own line: "One-off boosts +€200.00, in Unallocated surplus". TalkBack
      gets the same. The "One-off boost" key shows only when the month has one.
  - **Surplus chart:** the bar is split into the month's own part (closing plus boosts) and the
    one-off part.
    - Own part above zero: it is drawn as before, and the one-off segment sits on top after a 2 dp
      gap. Only the end away from zero is rounded.
    - Own part below zero (a month that took more than the one-off gave, or a later month with only
      a boost): the own part goes down as before, and the one-off segment rises from zero.
      *Superseded on 2026-12-12 by Q64:* the one-offs first cover what the month took, and every bar
      runs from zero to its result.
    - The one-off segment is always solid, closed month or not, forecast or not: the money is in the
      surplus already. *Superseded on 2026-12-12 by Q62:* it is lighter, with an outline, until its
      month is closed.
    - The scale reaches the one-off segment too. *It missed the own part's end below zero; fixed on
      2026-12-12.* *Since Q64 (same day) a bar never goes past its result, so the scale reaches
      only results and totals.*
    - "Not closed yet" is keyed only when there is a lighter part to explain. A month whose result is
      all one-off has none. *Since Q62 every month not closed yet has a lighter part.*
  - **Forecast months** get the same segment on their hatched bar. `SurplusProjection.oneOffs` is
    new, and their breakdown names the one-off part, since it is known, not forecast.
- **Later months (Q61):**
  - `SurplusHistory.later(ledger, after, through, start)` returns the months after `after` up to the
    last one no later than `through` whose one-offs net above zero. It is empty otherwise.
  - Each such month's result is its boosts plus its one-offs, or null with neither. Its total
    continues from the month under way's.
  - The ViewModel works them out only when there is no forecast. With one, the forecast months
    already cover the horizon and count their one-offs (`SurplusForecast`).
  - `Ready.later`, `selectedLater` and `aheadMonths` are new. `chartMonths` is the real months plus
    `aheadMonths`. The screen opens with the month under way and up to 3 of them in view, as for
    forecasts.
  - They are titled "February 2027 (planned)", not "(forecast)": nothing in them is forecast.
  - The burn-down section says "Hasn't started yet", as it does for a forecast month.
  - The breakdown (`LaterBreakdown`) lists "Hasn't started yet", the one-off and boost parts with
    the existing strings, and the surplus after the month.
  - Both charts give each later month a TalkBack tab.
  - The total line runs on through them, solid, since the amounts are known.
  - A one-off more than 12 months ahead still shows nowhere until it comes into range.
- **Code:**
  - `BurnDownDay.oneOffAdded`, `BurnDown.oneOffsAdded`, `BurnDownCalculator.of(…, oneOffs)`.
  - `drawRingedDiamond` and `diamondPath` are in `MonthChartFrame.kt`.
  - `surplusBar` and `SurplusBar` in `SurplusChart.kt`. `laterParts` and `laterDescription` are
    there too.
  - `monthTitle(…, planned)`.
  - Strings: `burn_down_one_offs`, `legend_one_off`, `history_month_planned`. Their Latvian
    ("Vienreizēji papildinājumi: …, nesadalītajā pārpalikumā", "Vienreizējs papildinājums",
    "… (plānots)") joins the translation awaiting the user's read.
  - Baseline Profiles: the charts screen and these classes aren't profiled, so no edit.
- **Verified:**
  - 583 tests (13 new):
    - `BurnDownTest` +3: the marker's day, before the month, after today and in Riga's zone. The
      line and the end are unchanged. Other months are left out.
    - `SurplusHistoryTest` +3 for `later`: up to the last one-off, a boost-only month in between, a
      month with nothing, the total, and empty past `through` or once removed.
    - `SpendingHistoryViewModelTest` +3:
      - a one-off on the burn-down
      - later months without a forecast, selectable and kept across a restart
      - none with a forecast, whose month carries its one-off
    - `SpendingHistoryContentTest` +4:
      - the burn-down's words and key
      - the surplus split and key
      - no "Not closed yet" key for a month that is all one-off
      - a later month's breakdown and both charts' tabs
    - `SurplusForecastTest`: one assertion more.
  - The full suite ran three times clean. Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, `-read-only`, debug build. Seed: a format 3 backup written
    by a temporary Robolectric test with a moving clock (deleted afterwards), restored through
    Downloads. Its contents:
    - October and November closed (€800 budget, +€115 and +€120)
    - in December, €320 spent by the 11th
    - an unused €200 one-off on the 5th
    - a €40 boost from Unallocated on the 8th
    - a €150 one-off for February 2027
    - no forecast (2 finished months)
  - **What the emulator showed:**
    - **Burn-down:** the diamond sits on the 5th and the line doesn't move. "One-off boosts +€200.00,
      in Unallocated surplus" shows, the "One-off boost" key is next to "Boost added", and the line
      ends at €520.00 left, the Overview's figure.
    - **December's surplus bar:** a pale €480 part (closing €520 less the €40 boost) with a solid
      green €200 segment above it. The breakdown reads "+€520.00 · −€40.00 · +€200.00", for €680.
    - **Later months:** January and February 2027 follow as "(planned)". February is a green €150
      bar and January has none. The total runs €235 → €915 → €915 → €1,065, which is the saved
      surplus €545 plus €520 from closing December now. Tapping February shows its breakdown, and
      the burn-down says "Hasn't started yet".
    - Dark mode, Latvian and font scale 1.5: the diamond and the segment stay clear, and the Latvian
      one-off line wraps to two lines without being cut off.
    - **Second seed,** with July–November closed (forecast on): a €150 one-off for January is a
      solid green segment on its hatched bar, under the whisker. No "(planned)" months are added.
      January's breakdown lists "One-off boosts: +€150.00".
  - **R8 release build** with a throwaway key, the first seed restored: the same burn-down, segment
    and planned months, and nothing in the crash log.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

## Surplus chart: split bars inside the plot, lighter one-offs until closed (2026-12-12)

- **Reported:** the surplus chart didn't look right any more.
  - Its bar no longer looked semi-transparent.
  - The red part of a bar ran past the grey column behind the selected month.
- **Why:** both came from the split bar added by Q60.
  - **Running past the plot:** a month with one-offs whose own part (closing plus boosts) is below
    zero draws that part down from zero, with the one-off segment rising from zero.
    - `surplusScale` counted the month's net result, its running total and its one-offs, but not the
      own part's end (result less one-offs).
    - Example: a €500 one-off with €450 of it boosted into Food and spent nets +€200, but its own
      part is −€300.
    - With every other figure at or above zero the scale stopped at zero. The red part then hung
      below the plot, over the month labels and the legend: `horizontalScroll` doesn't clip
      vertically, and the grey column ends at the plot's bottom.
  - **Not semi-transparent:** Q60 drew the one-off segment solid in every month, including the month
    under way. Before Q60 that month was one lighter bar.
- **Q62 One-off segment in a month not closed yet** (the recommended option): it follows its month,
  like the rest of the bar.
  - It is lighter (35 %) with an outline of the full green while the month isn't closed: the month
    under way, planned months (Q61) and forecast months.
  - It is solid once the month is closed.
  - On a forecast bar it is lighter with an outline, not hatched, since the amount is known.
  - Supersedes Q60's "always solid". The other options were keeping it solid and only fixing the
    scale, or dropping the segment for one lighter bar as before Q60.
- **Changes:**
  - `surplusScale` also reaches `result − oneOffs` for real and later months, and
    `expected − oneOffs` for forecast months. That equals the result when there are no one-offs.
    *Superseded later the same day by Q64:* with net bars the scale no longer needs either.
  - `SurplusChart` draws both parts of a real or later month's bar with one local `drawPart`
    (solid, or lighter with an outline). A forecast month's one-off part uses it as not closed.
  - `SurplusLegend` keys "Not closed yet" whenever a shown month has a result and isn't closed, or a
    forecast month has a one-off. The "all one-off" exception is gone. The "One-off boost" key stays
    a solid swatch: it names the colour, and "Not closed yet" explains the lighter fill, as for blue.
  - The 2 dp gap between the parts is unchanged. With both parts outlined it still shows (about
    1 dp clear), checked on the emulator.
  - No ledger, database, backup, settings or string change. Baseline Profiles: the charts screen
    isn't profiled, so no edit.
- **Verified:**
  - 586 tests (3 new, 1 reversed):
    - `ChartScaleTest` +2: a month nets +€100 from a €500 one-off, so its own part is −€400, and the
      scale reaches it. A forecast month's own part below zero is reached too.
    - `SpendingHistoryContentTest`:
      - "a month with nothing but a one-off has no lighter bar to explain" is reversed: an open,
        all-one-off month now keys "Not closed yet".
      - +1: a closed all-one-off month keys it not.
  - The full suite ran three times clean. Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, `-read-only`, debug build. Seeds: format 3 backups written
    by a temporary Robolectric test with a moving clock (deleted afterwards), restored through
    Downloads.
    - **First seed,** no forecast:
      - October closed (+€115).
      - November closed, with a €100 one-off: +€300.
      - In December, a €500 one-off, a €450 Food boost from Unallocated, and €1,100 spent of
        €1,250. Closing now gives +€150, for +€200 in all.
      - A €150 one-off for February 2027.
    - **`main` on the first seed** shows the report: December's red part runs below the €0 line and
      the grey column, over "Not closed yet" in the legend, and every green segment is solid.
    - **This branch on the first seed:**
      - The scale runs from −€500 to €1,000. December's −€300 part ends inside the plot and the grey
        column.
      - December's and February's green segments are lighter with an outline. November's is solid.
      - "Not closed yet" is keyed.
      - Checked in dark mode, and in Latvian at font scale 1.5.
    - **Second seed,** July–November closed (forecast on), with the same December and a €150 one-off
      for January: January's one-off segment is lighter and outlined on its hatched bar, under the
      whisker, with the gap clear.
    - **Third seed,** with a €100 boost and €700 spent in December: its own part is +€100 and lighter,
      the lighter €500 segment sits on top, and the gap between the two outlines shows.
  - **R8 release build** with a throwaway key, the first seed restored: the same chart, and nothing
    in the crash log.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

## Month-end surplus on the Overview, net surplus bars (2026-12-12)

- **Reported:**
  - The "Saved surplus / Debt" card on each Overview month page showed today's figures, whatever
    month was on screen. The owner wants a closed month's debt as it was at the end of that month,
    and today's figures for a month that isn't closed.
  - In the surplus chart, the one month the owner had closed had a one-off boost. Its red part went
    down by the whole amount the month took and its green part rose from zero (Q60), so the running
    total ended above the bottom of the red. The one-off didn't seem to reduce the red at all.
- **Q63 Saved surplus on a closed month's card** (the recommended option): it shows the month's end
  too, like the debt. A line under the figures says "At the end of November 2026". The other option
  was the debt alone, with saved surplus still today's.
- **Q64 A month with one-offs whose own part is below zero** (the recommended option): a net bar.
  - Every bar runs from zero to the month's result, so the line always moves by exactly the bar.
  - The one-offs first cover what the month took (its closing and its boosts), and only what is left
    of them is the green segment.
  - A month that took more than its one-offs gave is a red bar down to its result. Its one-offs are
    named only in the breakdown's words (and by the burn-down's diamond, Q60).
  - Supersedes Q60's rule for an own part below zero, and Q62's change to `surplusScale` for it.
  - The other option kept the net bar but also drew the covered part of the one-off pale green past
    the red's end.
- **What "the end of the month" counts** (`SurplusLedger.atEndOf`):
  - Everything that belongs to the month or an earlier one, whenever it was recorded: closes by
    `sourceMonth`, and boosts and one-offs by `targetMonth`, as `SurplusHistory` counts them. So a
    close posted on 2 December counts for November. A boost for November added in December, before
    November was closed, counts too, as the smaller close it made does.
  - Anything else recorded by the month's last day, in the clock's zone: transfers, and boosts and
    one-offs for later months. A close of a later month never counts, even an early one.
  - So a pay-off made after the month ended is the next month's, even before the month was closed.
  - Money that came in later to cover a month shows as debt at that month's end. For example, a
    December one-off spent on a boost for November leaves Unallocated below zero at November's end.
    The card shows totals, and the total is right: November ended that much short.
  - A category deleted after the month was a pocket of its own then, so only categories deleted by
    the month's last day merge into Unallocated for it.
  - A month that isn't closed, the current one included, shows today's balances as before. So does a
    later month. The Surplus tab and the widget are unchanged. *Superseded in part later the same
    day by Q65:* a past month that isn't closed shows its own end too; the current month, unless
    closed early, and later months still show today's.
  - Only the card changes. The month's figures still take debt out of the open month under way
    only (Q43), from today's balances.
- **No ledger, database, backup or settings change.** The reopen rule is untouched.
- **Code:**
  - `SurplusLedger.atEndOf(entries, month, zone)` in `domain/surplus/Ledger.kt`.
  - `OverviewViewModel.monthEndBalances` and `OverviewUiState.Ready.surplusAtEndOf`.
    `SurplusShortcut` takes it and shows `surplus_at_month_end`.
  - `surplusBarParts` / `SurplusBarParts` and `hasOneOffPart` in `SurplusChart.kt`. `surplusBar`
    lost its branch where the one-off rose from zero. `surplusScale` reaches results, totals and
    forecast ranges only.
  - `SurplusLegend` keys "One-off boost" only when a drawn bar has a one-off part, so the key never
    names a colour the chart doesn't show. The forecast clause of "Not closed yet" follows it.
  - String `surplus_at_month_end`: "At the end of %1$s". Latvian "Mēneša beigās (%1$s)", which
    avoids declining the month. It joins the translation awaiting the owner's read.
  - Baseline Profiles: `OverviewUiState$Ready`'s two constructors and `SurplusShortcut` with its
    lambda were hand-edited in both files, from `javap -p -s`.
    - Seen while checking: the profile's `ComposableSingletons$OverviewScreenKt` lambdas have names
      today's compiler doesn't produce (other hashes, and no `_` before `$lambda`). `main` compiles
      to the same names as this branch, so they were stale before. Left alone; a regeneration would
      fix them.
- **Verified:**
  - 598 tests (12 new, 2 reversed):
    - `MonthEndLedgerTest` +4 (new):
      - a close posted after the month counts; a re-close in a later month counts; an early close
        of the next month doesn't
      - a pay-off on the 30th counts; one just after midnight on the 1st in Riga doesn't (still
        30 November in UTC); the next month sees it paid
      - a boost for the month added after it ended
      - a one-off for a later month counts once added, and its removal doesn't; a one-off added in
        December for November does; one for December doesn't
    - `SurplusBarTest` +5 (new): stacked, partly covered, more than covered, no one-off, nothing.
    - `ChartScaleTest`: the two Q62 tests are reversed. A net bar's scale stops at its result, and a
      forecast month's at its range, not its one-offs.
    - `OverviewViewModelTest` +1 and more assertions:
      - March, closed, keeps its €40 debt and €50 saved after April's pay-off; April reads today
      - `surplusAtEndOf` is set for a closed month only, and May reads today's €40
      - new: a category deleted since the month is still a pocket of its own at the month's end
    - `OverviewContentTest` +1: the "At the end of April 2026" line on a closed month's card, and
      none on an open month's.
    - `SpendingHistoryContentTest` +1: a closed month that nets −€100 with a €200 one-off has no
      "One-off boost" key, and its breakdown still lists the closing and the one-off.
  - The full suite ran three times clean. Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, `-read-only`, debug build. Seed: a format 3 backup written
    by a temporary Robolectric test with a moving clock (deleted afterwards), restored through
    Downloads.
    - October: Food +€50 and Fun −€40, closed on 2 November.
    - November: a €200 one-off on the 5th, Fun's debt paid from all surplus on the 20th, Food €250
      over. Closed on 2 December.
    - December: €160 of Food's debt paid on the 5th, €130 spent by the 9th.
  - **`main` on the seed** shows both reports:
    - November's card shows today's €0.00 saved and €40.00 debt.
    - November's bar is red down to −€250 and green up to +€200, with the total at −€40.
  - **This branch on the seed:**
    - November's card reads €160.00 saved and €200.00 debt, "At the end of November 2026".
    - October's reads €50.00 and €40.00, at its end.
    - December and January read today's €0.00 and €40.00, without the line.
    - November's bar is red down to −€50, and the total steps from €10 to −€40. The scale runs from
      −€100 to €300. There is no "One-off boost" key, and the breakdown still lists "Closing the
      month: −€250.00" and "One-off boosts: +€200.00".
    - Dark mode and Latvian at font scale 1.5: "Mēneša beigās (Novembris 2026)" fits on one line,
      and the chart reads the same.
  - **R8 release build** with a throwaway key (keystore and `keystore.properties` deleted
    afterwards), the seed restored: the same card and chart, and nothing in the crash log.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets.

## Past months' surplus card (2026-12-12)

- **Reported:** past months with no activity showed today's debt on the Overview's "Saved surplus /
  Debt" card. Only later months should show today's figures; months before the first activity
  shouldn't show debt.
- **Cause:** Q63 gave the card a month's end only for a closed month. Every other month, past ones
  included, showed today's balances.
- **Q65 A past month that has activity but isn't closed** (the recommended option): it shows its
  own end too, with the "At the end of …" line, like a closed month.
  - Every month before the current one shows the pockets as they stood at its end, closed or not.
  - The current month (unless closed early, which Q63 already covered) and later months show today's.
  - A month before the first activity has nothing in the ledger by its end, so it shows €0.00 saved
    and no debt. "First activity" needs no definition of its own.
  - The month's own close isn't counted until it is closed. The "isn't closed yet" banner is above.
  - Supersedes Q63's "a month that isn't closed shows today's balances" for past months.
  - The other option kept today's figures for an unclosed past month and blanked only the months
    before the first expense, budget or surplus entry.
- **Unchanged:**
  - The month's figures take debt out of the open month under way only (Q43).
  - The Surplus tab and the widget show today.
  - No ledger, database, backup or settings change. The reopen rule is untouched.
  - No new strings.
- **Code:**
  - `OverviewViewModel.observeMonth`: the card reads `monthEndBalances` and sets `surplusAtEndOf`
    when the month is closed **or before the current one**. `rows(...)` still asks only whether it
    is closed.
  - KDoc of `OverviewUiState.Ready.surplusAtEndOf` updated.
  - No signature changed, so the Baseline Profiles weren't touched.
- **Verified:**
  - 599 tests (1 new). `OverviewViewModelTest`: with February closed €40 over and March open,
    January shows nothing and March shows February's €40 debt "at its end", while April shows
    today's. After an April pay-off, April and May read today's zero and March still €40. Against
    the code before the change, the test fails on January (€40 instead of €0).
  - Full suite: runs 1, 2 and 4 clean. Run 3 had 2 failures in `BudgetsViewModelTest`, "Dispatchers.Main
    is used concurrently with setting it": the known flake. That test creates its ViewModels without
    `.clearedAfterTest()`. Found, not changed.
  - Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, `-read-only`, debug build. Seed: a format 3 backup written
    by a temporary Robolectric test with a moving clock (deleted afterwards), restored through
    Downloads.
    - October: Food +€50 and Fun −€40, closed on 2 November.
    - November: spending, left open.
    - December: €20 of Fun's debt paid from Food on the 5th, so today is €30 saved and €20 owed.
    - **What the pages showed:**
      - September (before any activity): €0.00 saved, no debt, "At the end of September 2026".
        Before the change it showed today's €30.00 and €20.00.
      - October (closed): €50.00 and €40.00, at its end, as before.
      - November (open, past): €50.00 and €40.00, "At the end of November 2026", under "This month
        isn't closed yet".
      - December and January: today's €30.00 and €20.00, without the line.
    - Latvian, dark mode, font scale 1.5: "Mēneša beigās (Novembris 2026)" and "(Septembris 2026)"
      each fit on one line.
  - Seen, not changed: September, with no budget and nothing in it, still gets the "This month isn't
    closed yet" banner, as every past open month does.
- **Not verified:** a real phone, TalkBack, landscape and tablets. No release build: the change is
  one condition in a ViewModel, with no new class or keep rule.

## Debt payoffs on the burn-down (2026-12-12)

- **Asked for:** a debt payoff should show on the "Budget left" chart the same as a boost, moving
  the line up.
- **Before:** the burn-down took today's debt off the month under way, so a payoff made mid-month
  raised the whole line, start included, instead of a step (a limit listed under Q50).
- **Q66** (both recommended options):
  - **What counts:** anything recorded during the month that lowers the debt. That covers Pay off,
    a move into a pocket in debt, a one-off boost while Unallocated is in debt, and a released boost
    going back to a pocket in debt. Debt from closing an earlier month stays in the start, whenever
    that month was closed. The line still ends at the Overview's "left".
    - The other option stepped on every change by date, so closing last month on the 3rd would
      drop or raise the line on the 3rd.
  - **Look:** the same blue rise and ringed dot as a boost. A boost and a payoff on the same day are
    one rise.
    - The key reads "Boost added", "Debt paid off" or "Boost or debt paid off", depending on what
      the month has.
    - Under the chart, after "Boosts", a line reads "Debt paid off +€90.00". It also goes in the
      TalkBack sentence's first group.
    - The other option was a separate colour with its own key.
  - Supersedes the Q50 limit "The debt is today's…". Amends Q51 (the guide rises with each payoff
    too) and Q57 (the guide ends at the debt still owed).
- **The rule:**
  - `SurplusLedger.paidOff(entries, month, zone)`: how much the debt (`owed`) fell on each day.
    - It reads the merged entries that balances read, so a deleted category's debt counts as
      Unallocated's.
    - It starts from every close, whenever recorded, plus every other entry from before the month's
      1st in the zone. Each later day's other entries then apply in turn, and each day on which
      `owed` fell gets the fall.
    - **A day on which the debt rose gets nothing.** That can only happen because a close recorded
      later is counted first: a pocket is emptied by a move, then a close recorded afterwards
      pushes it below zero. Such a rise stays in the start, so the start less the steps still ends
      at today's debt.
  - `BurnDownCalculator.of(…, paidOff)` puts each fall on a day the way boosts are put on days.
    `BurnDown.debt` is now the debt the month started with: what is still owed plus everything paid
    off since the 1st. `start` is `overallAvailable` less the boosts added and the debt paid off, so
    the last day still ends at `overallLeft`.
  - Only a month that carries debt gets payoffs: the open month under way with a budget.
    `MonthSummaryCalculator.carriesDebt` was pulled out of `withDebt` for this. It's needed because
    a month whose debt was paid off in full still carries debt, yet its summary shows zero debt.
    Past and closed months carry none, as before.
  - **Guide:** `available − expectedSpend(available + owed, d, N)`, with `owed` the debt still
    owed on that day.
    - `available + owed` is the budget before debt plus the boosts so far, which a payoff doesn't
      change. So a payoff raises the guide by its whole amount (a boost raises it by boost ×
      (N − d) / N), and the guide ends at −(debt still owed).
    - Without debt it is the old formula to the cent. Once the debt is fully paid off, on today the
      guide is again the Overview's pace guide.
    - Ending above the guide's end now means the month itself came out ahead (budget and boosts
      less spending), with no debt counted in.
  - A one-off boost into Unallocated while it is in debt is both a diamond (Q60) and a step, for
    the part of it that paid the debt off. That part changes the Overview's "left", so the line has
    to move for it.
- **Unchanged:** the Overview, the widget, the daily amount and the reopen rule. There is no
  ledger, database, backup or settings change.
- **Code:**
  - `domain/surplus/Ledger.kt`: `SurplusLedger.paidOff`.
  - `domain/calculation/MonthSummaryCalculator.kt`: `carriesDebt`.
  - `domain/calculation/BurnDown.kt`:
    - `BurnDownDay.paidOff`, `owed` and `rise` (boosts plus payoffs).
    - `BurnDown.paidOff` and `owed`.
    - `guide(available, owed, elapsed)`, with the shorthands `guide(elapsed)` (from the last day
      shown) and `guide(day, elapsed)`.
  - `SpendingHistoryViewModel`: it merges the ledger once and passes the payoffs for the month
    that carries debt.
  - `BurnDownChart.kt`: one rise per day for `rise`, the guide with `owed`, `burnDownPaidOff`,
    `burnDownRiseKey`, and the TalkBack sentence. `SpendingHistoryScreen.kt`: the words line and the
    key.
  - New strings `burn_down_paid_off`, `burn_down_legend_paid_off` and
    `burn_down_legend_boost_or_paid_off`. Their Latvian ("Parāds nomaksāts: %1$s", "Parāds
    nomaksāts", "Papildinājums vai nomaksāts parāds") joins the translation awaiting the user's
    read.
  - Baseline Profiles: the burn-down classes aren't in either profile file; no edit.
- **Verified:**
  - 614 tests (15 new), three clean full runs:
    - `BurnDownTest`:
      - a payoff steps the line on its day, with the start naming the debt before it
      - the guide rises by the whole payoff and ends at −owed
      - a debt paid off in full still shows in the start, and the guide is then the Overview's
      - a payoff from before the month is in the start; one dated after today counts on today
      - a boost and a payoff on the same day are one rise
    - `PaidOffTest` (new), for `SurplusLedger.paidOff`:
      - a Pay off and a move into a pocket in debt, each counted for what it paid
      - a one-off into Unallocated in debt, and a boost released into a pocket in debt
      - a close recorded mid-month is carried in
      - a deleted category's debt, paid off through Unallocated
      - the reordered rise gets no step
      - days are the zone's
    - `SpendingHistoryViewModelTest`: a real `transferFromAll` on the clock's day. A closed month
      gets no payoffs.
    - `SpendingHistoryContentTest`: the words line, the TalkBack sentence and the three key labels.
    - `ChartScaleTest`: the scale reaches only down to the debt still owed.
  - Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, headless and `-read-only`, debug build, on 12 December.
    Seed: a format 3 backup written by a temporary Robolectric test with a moving clock (deleted
    afterwards), restored through Downloads.
    - Budget: €1,000, with Food €600 and Fun €400.
    - October closed on 2 November with Fun €80 over. November closed on 2 December, leaving Food
      owing €50 and Fun €70.
    - December so far:
      - €200 of Food spending on the 3rd
      - a €150 one-off on the 4th
      - €60 of Fun spending on the 5th
      - Fun's €70 paid off from all surplus on the 6th
      - €150 of Food spending on the 8th
      - a €30 Food boost from all surplus on the 9th
      - €20 of Food's debt paid off on the 10th
    - **Overview:** €590.00 left, €30.00 saved, €30.00 owed.
    - **Burn-down:**
      - It starts at €880 and drops on the 3rd. The diamond is on the 4th.
      - A €70 rise on the 6th, where the dashed guide also steps up by the full €70. Then the boost's
        dot on the 9th and the €20 payoff's dot on the 10th. The guide ends just below zero, at
        −€30.
      - The line ends at €590.
      - The rises of €20 and €30 are mostly covered by their dots at this scale, as small boosts
        already were.
    - **Words:** "Started with €880.00, after €120.00 of debt", "Boosts +€30.00", "Debt paid off
      +€90.00", the one-off line, "€590.00 left" and "At an even pace, €601.29 would be left by
      today". The key reads "Boost or debt paid off". The TalkBack description reads "… · Boosts
      +€30.00 · Debt paid off +€90.00. …".
    - **Latvian, dark mode, font scale 1.5:** "Parāds nomaksāts: +90,00 €". The key "Papildinājums
      vai nomaksāts parāds" wraps onto two lines in the `FlowRow`, and everything is readable.
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets. No release build: no
  new class needs a keep rule, and the history screen isn't profiled.

## Interest on debt (2026-12-14)

- **Asked for:** a "metagame" on debt, to discourage taking more on:
  - a yearly interest rate that can be set
  - the current month's interest shown as an estimate that follows the rate
  - closed months keeping their interest and the rate it was charged at
  - closing a month that accrued interest adds it to the debt
  - each month saying plainly that it accrued interest
  - a 4th chart with two lines: interest over the past 12 months and overall
- This changes the ledger model, so the questions went to the owner first. **Q67–Q70**, all the
  recommended options:
  - **Q67, what interest is charged on:** the average daily debt over the month, pocket by pocket.
    A Pay off mid-month cuts it.
    - The other options were the debt at the end of the month, or the debt at its start.
  - **Q68, reopening:** takes the month's interest back with the rest of its close. The month is
    open again, so it shows an estimate at today's rate, and closing it again charges at the rate
    then in force. The reopen refusal rule is unchanged (see Open questions).
    - The other option kept the interest through a reopen.
  - **Q69, which pocket is charged:** each pocket in debt is charged its own interest. A deleted
    category's debt counts as Unallocated's, as balances already treat it (`SurplusLedger.merged`).
    - The other option charged everything to Unallocated.
  - **Q70, the chart:** closed months show what they charged. Open months, the current one
    included, show what closing them now would charge at today's rate, with hollow dots. The chart
    is hidden until a rate is set or interest has been charged.
    - The other option drew closed months only.
- **The rate:**
  - A percentage a year from 0 to 100 with up to two decimals, stored as basis points
    (`domain/model/InterestRate.kt`). The parser takes "12", "12.5" or "12,5", with or without a
    trailing "%". Blank or 0 means off.
  - It is off until set, so nothing changes for anyone who doesn't set one. Turning it off removes
    the DataStore key (`debt_interest_rate_bp`).
  - The rate in force when a month is closed applies to its whole month, and the closure records
    it. Months closed before this change have no rate (null); months closed while it is off record
    0.
- **The formula** (`DebtInterest.forMonth`):
  - For each pocket, add up its debt at the end of each day of the month in the clock's zone, then
    multiply by rate ÷ (12 × days in the month) and round half-up to the minor unit. A debt held
    all month therefore costs exactly a twelfth of the yearly rate.
  - A pocket whose interest rounds to nothing gets no entry, because ledger amounts must be
    positive.
  - The daily walk follows `paidOff`'s convention. The month starts from every close and interest
    charge of an *earlier* month (by `sourceMonth`, whenever it was recorded), plus every other
    entry recorded before the 1st. Each day then applies the other entries recorded on it. Closes
    and interest of this month or a later one never count.
  - Days after today stay at today's debt, since nothing can be recorded on them yet. That is the
    estimate, and closing the current month early charges it.
  - Interest that has been charged is debt, so the next month charges interest on it.
- **Charged once per close:**
  - A close posts interest (`INTEREST_CHARGE`, with the month as `sourceMonth`) only while the
    month has no net interest.
  - A re-close after changes neither charges again nor changes the rate. Its new revision copies
    the rate from the one before.
  - A reopen posts an `INTEREST_REVERSAL` for each pocket's net interest, on the pocket it was
    charged to. The next close then charges again at the rate in force.
- **Ledger:**
  - The new types `INTEREST_CHARGE(-1)` and `INTEREST_REVERSAL(+1)` are `isInterest`, not
    `isClosure`. So `closureNet`, `closingEffect` and the "changed since closing" check are
    unchanged.
  - `belongsToSourceMonth` (a close or interest) replaces `isClosure` in `atEndOf` and `paidOff`.
    November's interest, charged on 2 December, is November's at its end, and isn't read as a rise
    in December's debt.
  - `PocketBreakdown.interest` is part of `available`.
- **Deviation:** the reopen check now leaves the month's own interest out of the balances it reads.
  The reopen takes that interest back in the same step. Counting it would refuse a reopen that was
  allowed before interest existed: a pocket that still holds exactly what the close credited, less
  the interest, would read as short by the interest. The rule itself, refusing when a close credit
  has been moved or reserved, is unchanged.
- **What it changes, and what it doesn't:**
  - Only interest already charged is debt. It comes off the open month under way like any other
    debt (Q43), through the balances. The Overview's "left", the pace, the daily amount and the
    widget have no new code.
  - The surplus chart counts each month's interest in its result: charged for closed months, the
    estimate for open ones (it shows "if closed now", as in Q55). The running total therefore
    still matches the ledger. `MonthSurplus.interest` is zero or negative, and `closing` leaves it
    out.
  - Forecast months and later months have no interest.
- **Screens:**
  - **Settings:** a "Debt" section with an "Interest on debt" row reading "Off. Set a yearly
    rate…" or "12.5% a year". It opens a dialog with a "Yearly rate" field ("% a year" suffix,
    decimal keyboard), a paragraph on how it works, and an error for anything that doesn't parse,
    which also disables Save.
  - **Overview:** a line under Debt on the surplus card. For an open month up to the current one:
    "Interest for this month: about €0.40 (12% a year)". For a closed month: "Interest charged
    for this month: €0.40 (12% a year)", at its locked rate, or without a rate if it was closed
    before this change. It isn't shown when there is nothing to charge, or for later months.
  - **Month close:**
    - Each pocket in debt has a line "Interest on its debt: €0.40". The debt sentence counts the
      interest ("Pays off its €40.40 debt").
    - An "Interest on debt −€0.40" row above the total, with "12% a year, on this month's average
      debt. Added to the debt when you close the month." or "Added to the debt at 12% a year when
      the month was closed".
    - The net includes the interest. A future month shows none.
  - **Surplus tab:** history rows "Interest on debt, November 2026" and "Interest taken back,
    November 2026" (the reversal hides the reopen note, as a reopen does). The pocket breakdown has
    "Interest −€0.30".
  - **Charts, the 4th chart:** "Interest on debt", after the surplus chart's key and before the
    month breakdown, so selecting a month doesn't move it.
    - It shares the months, scroll, selection and y-axis width with the charts above. Later months
      are laid out empty.
    - Two 2dp lines with ringed dots: "Past 12 months" (the month and the 11 before it) in
      `ChartColors.negative`, since it's money taken from the surplus, and "Overall" in the text
      colour, like the surplus total. Months not closed yet have hollow dots, keyed "Not closed
      yet".
    - The scale runs from zero to the highest overall total.
    - Until interest is more than a year old the two lines are one. The past year's is drawn on
      top, and "Until interest is more than a year old, both lines are the same." says so.
    - Each month has a TalkBack description: "March 2026: Interest charged: €1.20 (12% a year).
      Past 12 months: €1.20 · Overall: €1.20". The breakdown repeats the same two lines.
    - The breakdown's surplus split ("Closing the month", "Boosts…") gains "Interest on debt:
      −€1.20".
    - Colours, checked with the dataviz skill's validator against `onSurface`: the red against the
      text colour has a colour-blind ΔE of 30.8 (light) and 24.6 (dark), normal-vision ΔE of 44.1
      and 29.0, and passing contrast. Its lightness-band and chroma checks fail only for the
      neutral ink, which is the existing total line's colour. The lines also differ by key and by
      the words under the chart, so colour isn't the only signal.
- **Persistence:**
  - **Database 4:** `month_closures.interestRateBp INTEGER`, nullable (`MIGRATION_3_4`, schema
    `4.json`). The ledger types are stored as text, so they need no column.
  - **Backup format 4:** `settings.interestRateBp` and `monthClosures[].interestRateBp`, both
    optional. A version 3 file restores with interest off and no rates. The validator refuses a
    rate out of range, and a close or interest entry without a `sourceMonth`.
  - **Settings:** `SettingsRepository.interestRate` (a stored value out of range reads as off) and
    `setInterestRate`.
  - `SurplusRepository` takes the rate as a `Flow` (default off), wired from settings in
    `AppContainer`. `closeMonth` reads the rate before its transaction and works the interest out
    from the merged ledger inside it. `observeCloseState` carries the month's `InterestFigure`, and
    `closedRates` gives each closed month's rate.
- **Code:**
  - New `domain/model/InterestRate.kt`, `domain/surplus/DebtInterest.kt` (`MonthInterest`,
    `InterestFigure`, `DebtInterest`), `domain/surplus/InterestHistory.kt` and
    `ui/history/InterestChart.kt`.
  - `Ledger.kt`: `interestNet`, `interestByMonth`, the types and `belongsToSourceMonth`.
    `MonthFinalizer.close(…, interest)` and `reopen`. `SurplusHistory.months(…, interestEstimates)`.
  - `ui/components/Formatters.kt`: `interestPercent`, `interestRateText` and `interestAmountText`.
  - `SurplusDao.observeClosedRates`.
- **Strings:** 24 new, in both languages, plus `amount_with_rate` ("%1$s (%2$s)"), which isn't
  translated. `interest_rate_suffix` is `formatted="false"`, since its "%" isn't a placeholder.
  The Latvian joins the translation awaiting the owner's read:
  - "Procenti par parādu" (the setting, the chart's heading and the history rows), "%1$s %% gadā",
    "Izslēgti", "Gada likme", "% gadā"
  - "Katrs mēnesis ar parādu maksā divpadsmito daļu no šīs gada likmes, rēķinot no mēneša vidējā
    parāda. …"
  - "Procenti par šo mēnesi: aptuveni %1$s", "Par šo mēnesi pieskaitīti procenti: %1$s"
  - "Pēdējie 12 mēneši", "Kopā", "Pieskaitīti procenti: %1$s", "Procenti, ja noslēgtu tagad:
    %1$s", "Procentu nav", "Kamēr procenti nav vecāki par gadu, abas līnijas sakrīt."
  - "Procenti atcelti: %1$s", "Pieskaitīti parādam ar likmi %1$s, kad mēnesis tika noslēgts"
- **Baseline Profiles:** not regenerated. 32 rules in each file were rewritten from `javap`, and 4
  added:
  - the constructors of `SurplusRepository`, `OverviewUiState$Ready`, `MonthFigures`,
    `SettingsActions` and `SettingsUiState$Ready`
  - `SurplusShortcut` and its lambda (new hash `rPkRD4M`)
  - `OverviewViewModel$observeMonth$1–3`'s `invoke`s
  - Settings: the list's lambdas, renumbered from `$10` to `$13`; the undo dialog's state, moved
    from `$6`/`$7` to `$9`/`$10`; and `SettingsScreen$lambda$15`
  - `SettingsViewModel$uiState$1–3`, which became `$2–4`, plus the new `$1`
  - Every rule in an app class now matches the compiled code except `MonthPager$lambda$9`, which
    was already out of date on `main`. D8's synthetic lambdas can't be checked this way.
- **Verified:**
  - 669 tests (55 new), three clean full runs:
    - `DebtInterestTest` (new, 11):
      - a constant debt of €120 at 12% costs €1.20
      - a Pay off on the 16th halves it to €0.60, and a partial one on the 10th gives €0.78
      - each pocket on its own, with half-up rounding
      - a deleted category's debt charged to Unallocated
      - an earlier month's close recorded mid-month is carried in; the month's own and later
        closes are not
      - charged interest compounds; a reversal cancels it
      - days are the zone's, a rate of 0 charges nothing, and `charged`/`interestByMonth`
    - `MonthFinalizerInterestTest` (new, 7):
      - a close charges and records the rate
      - with nothing to charge the rate is still recorded, 0 when off
      - a re-close keeps the interest and the rate, including for a month closed before this
        change
      - a reopen reverses it, and the next close charges at the new rate
      - the reopen check leaves the month's own interest out, and the refusal is unchanged
    - `InterestHistoryTest` (new, 5) and `InterestRateTest` (new, 4): the 12-month window,
      overall, estimates; the parser and its limits.
    - `PaidOffTest`, `MonthEndLedgerTest` and `SurplusHistoryTest`: interest counts for its
      `sourceMonth`, and the running total matches the ledger with interest in it.
    - `MigrationTest`: 3 to 4 keeps a closure, with no rate.
    - `BackupCodecTest` and `BackupRepositoryTest`: a format 4 round trip, rates travelling with a
      backup, a format 3 file restoring with interest off, and the validator's new refusals.
    - `SurplusRepositoryTest`: the estimate follows the rate, a close locks it, a reopen estimates
      again, and a re-close charges at the new rate. Without a rate nothing is charged.
    - `PersistenceAndSettingsTest` and `SettingsViewModelTest`: the setting.
    - Content and ViewModel tests for Settings (the dialog, "12,5", 101 refused, blank turns it
      off), the Overview, month close, the Surplus tab and the charts (shown or hidden, the
      lines' note, TalkBack, the breakdown).
  - Lint: 0 errors; its 2 warnings are the version notices.
  - **Emulator** `Medium_Phone_API_37.0`, headless and `-read-only`, on 14 December.
    Seed: a format 4 backup written by a temporary Robolectric test with a moving clock (deleted
    afterwards), restored through Downloads.
    - Budget €1,000 (Food €600, Fun €400) from September 2025. Each month Food spent €550 and Fun
      €480, Fun got €50 from all surplus on the 10th, and the month was closed on the 2nd of the
      next. The rate was 10% in 2025 and 12% from January. December so far: Food €200, Fun €150,
      a payoff on the 10th.
    - **Overview, December:** "Interest for this month: about €4.99 (12% a year)" under Debt
      €484.69, matching (9 × €534.69 + 22 × €484.69) ÷ 31 × 1%. Setting 6% changed it to "about
      €2.50 (6% a year)". November still read "Interest charged for this month: €4.65 (12% a
      year)" and June "€2.97 (12% a year)".
    - **Settings:** the "Debt" section and "12% a year"; the dialog opens with the rate selected,
      a "% a year" suffix and a number keyboard. About reads "Data version 4 · backup format 4".
    - **Charts:** the 4th chart after the surplus chart's key, red past-year line over the overall
      line, the two parting after the first year, and December's hollow dots. Its key and the
      "Not closed yet" entry. TalkBack: "October 2025: Interest charged: €0.37 (10% a year).
      Past 12 months: €0.37 · Overall: €0.37" and "December 2026 (so far): Interest if closed now:
      €2.50 (6% a year). …". The breakdown's surplus split had "Interest on debt: −€2.50".
    - **Closing December** after another €300 of Fun spending: the close screen read "Leaves it
      €537.19 in debt", "Interest on its debt: €2.50", the "Interest on debt −€2.50" row with "6%
      a year, on this month's average debt…", and a net of +€347.50. After closing, Debt was
      €537.19, with "Interest charged for this month: €2.50 (6% a year)".
    - **Locked, then reopened:** at 24% the closed month still read 6%, and its review "Added to
      the debt at 6% a year when the month was closed". Reopening put Debt back to €484.69, and
      the estimate became "about €9.98 (24% a year)". The Surplus tab listed "Interest on debt,
      December 2026 −€2.50", "Interest taken back, December 2026", and Fun's breakdown
      "Interest −€34.69".
    - **Latvian, dark mode, font scale 1.5:** "Procenti par šo mēnesi: aptuveni 9,98 € (24 %
      gadā)", the chart's heading and key ("Pēdējie 12 mēneši", "Kopā", "Vēl nav noslēgts") and
      the breakdown all readable; long lines wrap.
    - **Upgrade from `main`:** its APK, built in a temporary worktree, restored the same data as a
      format 3 file (rates and interest entries removed, checksum recomputed): "Data version 3 ·
      backup format 3". Installing this build over it opened without error on "Data version 4 ·
      backup format 4", with interest off, no interest line and no 4th chart. Setting 12% showed
      "about €4.65" and the chart, with "Until interest is more than a year old, both lines are
      the same."
    - **Release build** (R8, throwaway keystore outside the repo, deleted afterwards): restored the
      format 4 file with its 12% rate. The Overview estimate, the chart's TalkBack descriptions
      and a close of December (+€250 paying off part of Fun's debt, "Interest on its debt: €4.99")
      all worked, and Debt then read "Interest charged for this month: €4.99 (12% a year)".
- **Not verified:** a real phone, TalkBack spoken aloud, landscape and tablets. The widget wasn't
  looked at: it has no new code, and charged interest reaches it through the balances like any
  debt. The Baseline Profiles' effect on startup wasn't measured (they were hand-edited, not
  regenerated or benchmarked).

## Open questions

- Reopening a month that paid off a debt (see "Debt, and amounts that aren't set"): change the
  refusal rule as proposed there, or leave it?
- Per-category forecasts (Q56): keep them stacked on the spending chart, or go back to total-only
  bars, once you've seen them?
