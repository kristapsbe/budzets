# Budzets

An offline Android budgeting app. You log expenses, set daily, weekly or monthly targets
overall and per category, and close each month to turn unspent budget into surplus. That surplus
can be moved between categories or used to boost a later month, and one-off boosts add extra money
to it. A home-screen widget shows the
month at a glance, and backups are files you save yourself to Google Drive or the phone.

- **Spec:** `PROJECT_PLAN.md`.
- **Decisions and deviations, phase by phase:** `IMPLEMENTATION_NOTES.md`. Read it before
  changing behaviour.
- **Working rules, commands and checklists for Claude Code:** `CLAUDE.md`. Changes go through a
  feature branch and a pull request, never straight to `main`.

## Building

Requirements: Android Studio with its bundled JDK, and the Android SDK (compileSdk 37.2). The
project uses Gradle 9.8.1 and AGP 9.5.1, and supports Android 9 (API 28) and up.

Kotlin is 2.4.21: the `kotlin` version in `gradle/libs.versions.toml`. AGP 9 bundles an older
Kotlin, and the Compose and serialization plugins at that version lift the build to it.
`./gradlew buildEnvironment` shows the version in use.

```sh
# Command-line builds need a JDK; Android Studio's works:
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"

./gradlew assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest        # all unit and UI tests, on the JVM (Robolectric)
./gradlew lintDebug
./gradlew connectedDebugAndroidTest   # needs a device or emulator
```

### Release builds

Release builds are shrunk and optimized with R8, the app's own code as well as the libraries.
Keep rules live in `app/src/main/keepRules/`. Some problems only show up in a release build, so
always try one on a device; check the widget as well as the app.

Signing reads a git-ignored `keystore.properties` in the project root. Without that file,
`assembleRelease` produces an unsigned APK.

```sh
keytool -genkeypair -keystore ~/keys/budzets.jks -alias budzets -keyalg RSA -keysize 4096 -validity 10000
```

```properties
# keystore.properties — never commit this file or the keystore
storeFile=/Users/you/keys/budzets.jks
storePassword=…
keyAlias=budzets
keyPassword=…
```

`./gradlew assembleRelease` then writes `app/build/outputs/apk/release/app-release.apk`. Keep the
keystore safe: an update can only be installed over the app if it is signed with the same key.

### Start-up performance

Judge speed on a release-like build, never on debug. A debuggable build runs without R8 and
without compiled code: it took about 2.3× as long to show Overview in our measurements, and it
stutters for the first seconds. In Android Studio, pick the `benchmarkRelease` variant in the
Build Variants panel. It is minified like release and signed with the debug key, so it installs
over a debug build and keeps its data. The debugger can't attach to it.

The app ships a Baseline Profile (`app/src/release/generated/baselineProfiles/`). It lists the
code start-up and the main screens use, so Android compiles that code ahead of time. Play applies
it at install time. A sideloaded APK gets it from the device's background compilation, usually
overnight, so its first launches are still uncompiled.

The `baselineprofile` module generates that profile and measures cold start. Both tasks need a
device or emulator with API 33 or later (or a rooted one):

```sh
./gradlew :app:generateBaselineProfile      # rewrites the two profile files; commit them
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=lv.kristapsbe.budzets.baselineprofile.StartupBenchmark
```

Regenerate the profile after larger UI changes. The journey it records
(`baselineprofile/.../Journeys.kt`) finds things by their labels, so update it when those change.
Results land in `baselineprofile/build/outputs/connected_android_test_additional_output/`. Emulator timings are
only good for comparing runs with each other. Both tasks uninstall the app afterwards, data
included; pass `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true` to keep it.

## Architecture

The app module, layered by package under `lv.kristapsbe.budzets`, plus `baselineprofile` (see
Start-up performance above):

| Package | What it holds |
|---|---|
| `domain` | Pure Kotlin rules with no Android code: money in minor units, budget planning (the plan is the highest monthly equivalent of the targets), pace, month close, and the append-only surplus ledger. |
| `data` | Room database (`local`), repositories exposing `Flow`s, DataStore settings, and `backup` (file format, validation, restore). |
| `ui` | Jetpack Compose screens, each with a ViewModel; navigation in `ui/navigation`. |
| `widget` | Glance widget, reading the same repositories as the app. |

`AppContainer` creates the dependencies; there is no DI framework. Every write goes through
Room, so the screens and the widget update from Room's invalidation without extra hooks.

## Closed months and deleted categories

- **A closed month keeps its budgets.** Changing a budget or adding, archiving or deleting a
  category never reaches it. Its budgets are read-only; reopen the month to change them, which
  puts it back on the budgets as they now stand. Correcting an expense in a closed month is still
  allowed, and closing it again records the difference.
- **Deleting a category** can't be undone. Closed months keep it as it was. Its expenses in open
  months stay and count, marked "(deleted)". Its saved surplus, or debt, merges into Unallocated.
  Archive is the reversible option.
- **One-off boosts** add money from outside the budget to a month that isn't closed. The money goes
  straight into the Unallocated surplus, and changes no budget until you move it or use it for a
  boost. Settings has a note of your own to show under the amount when you add one, such as where
  that money usually goes.

## Debt

Overspending a category comes out of that category's saved surplus when the month closes. What the
surplus can't cover is debt: the category's surplus is below zero. Debt is shown apart from saved
surplus and never netted against it.

- **It comes out of the current month.** A category in debt has that much less to spend, and so
  does the month as a whole, until the debt is paid off. The daily amount, pace and widget follow.
- **A past month shows its own end.** On the Overview page of a past month, closed or not, the
  saved surplus and debt are as they stood at the end of that month, marked "At the end of November
  2026". That counts its close (once it is closed) and earlier months' closes, whenever they were
  made, and anything else done by its last day. So a month before you started shows nothing saved
  and no debt. The current month and later ones show today's figures, as the Surplus tab does.
- **Paying it off.** Spend less than the reduced amount and closing the month clears it, or use
  **Pay off** to move saved surplus in at once: on the Surplus tab, or on the category's spending
  from the Overview. It fills in the debt, or all that's saved if that is less, and takes it from
  all the saved surplus: Unallocated first, then the categories with the most. **Add surplus** does
  the same for a category that isn't in debt, with the amount left to you. That money is kept for
  the category; it doesn't change this month's budget.
- **Covering this month's overspending.** Use **Boost** on the category's spending, under the
  surplus line. It raises the category's budget for this month, filling in what the category is
  over by. It takes from all the saved surplus, starting with the category's own and then
  Unallocated, with one boost per pocket that gives. It isn't offered while the category is in
  debt: pay that off first.
- Closed, past and future months are shown without it, and so is a month with no budget.
- **Interest (optional).** Settings → *Interest on debt* sets a yearly rate (0–100%, off until
  set) to charge yourself for carrying debt.
  - Each category in debt is charged on its average daily debt over the month: a twelfth of the
    yearly rate for a debt held all month. Paying it off mid-month cuts the charge.
  - Closing a month adds its interest to the debt, and the month keeps the rate it was charged at.
    Closing it again after a change doesn't charge again. Reopening it takes the interest back, and
    the next close charges at the rate then in force.
  - The Overview says so under Debt: "Interest for this month: about €4.99 (12% a year)" while the
    month is open, and "Interest charged for this month: €4.65 (12% a year)" once it is closed. The
    month close screen lists it per category and in its total, and the Surplus tab lists each
    charge.
  - Interest not yet charged isn't debt, so it doesn't change the month's figures until the month
    is closed.
- **A category with no amount set counts as zero** in any month that has a budget, so everything
  spent in it is over.

## Spending by month

The chart icon in the Overview's top bar opens the charts screen. At the top, the burn-down shows
what is left of a month's budget day by day. It opens on the current month and follows any month
you tap in the charts below.
- The line starts at what the month could spend on its first day: the budget, less any debt
  carried into the month under way. That debt includes any of it paid off since.
- It falls with each day's spending. It steps up (blue) on the day a boost was added or debt was
  paid off, whether by Pay off, a move into a pocket in debt, or a one-off boost while Unallocated
  is in debt. The words under the chart name them ("Debt paid off +€60.00"). Debt from closing an
  earlier month stays in the start, whenever that month was closed.
- It runs to today, or to the end of a past month, and turns red below zero. In the current month
  it ends at the Overview's "left" figure.
- The dashed pace guide is what would be left spending the budget at an even pace. It rises with
  each boost.
  - Without debt it reaches zero at the month's end, and on today it is the Overview's pace guide.
  - With debt it spends the budget before the debt, so it ends at the debt still owed. Ending above
    that point means the month came out ahead; ending below it means the month overspent. A pay-off
    raises it by the whole amount.
- One-off boosts don't move the line, since they go to the surplus, not the budget. The exception
  is the part of one that pays off a debt in Unallocated, which steps the line up. Each is marked
  with a green diamond on the day it was added, and named under the chart ("One-off boosts +€200.00,
  in Unallocated surplus").
- A month with no budget shows "No budget set" in its place.

Forecasts are hatched, with whiskers for their likely range, and dotted where they are lines. They
start once 3 months are finished, and cover the 12 months after the current one.
- The model is a typical month at first, then the trend, and from 12 months the time of year as
  well. The line under the Spending heading says which.
- **Spending chart:** each coming month is stacked by category like a real month. Highlighting a
  category shows its own likely range.
- **Current month:** a grey hatched extension up to where it will likely end.
- **Surplus chart:** the coming months' likely results, and a tick on the current month where it
  will likely end. The current bar itself stays "if closed now". A dotted total runs on from the
  tick.
- **Burn-down:** a dotted path to the month's end, and "Likely €X left at the month's end".
- Tap a forecast month for its breakdown: each category's likely amount and range.

Under it, a chart of every month from the first expense (or
the first closed month, if earlier) to the current one, newest on the right. Each month is a bar stacked by category, largest on top, so
the order can change from month to month; a ribbon joins each category to the same category in the
next month. The dashed line is the month's budget including boosts (a closed month's is the budget
it was closed with). Tap a month to list its categories with amounts; tap a category there or in
the legend to highlight it across all months. More than eight categories: the eight spent on most
keep their own colour and the rest share one grey band.

Under it, the surplus chart, always shown, has what each month added to the saved surplus (blue,
above zero) or took from it (red, below), with a line for the running total. A month you haven't
closed counts as if you closed it now, drawn lighter; that includes the current month, as it stands
today. A month with no budget that was never closed counts nothing. Boosts funded by the surplus and
one-off boosts count in their month, so the breakdown splits a month's result into what closing gave
and what boosts took. Every bar runs from zero to the month's result, so the line moves by exactly
the bar. A month's one-off boosts first cover anything the month took, and what is left of them is a
green segment of its own on top of the bar, drawn lighter like the rest of it until the month is
closed. A month that took more than its one-offs gave is a red bar down to its result, and its
one-offs are named only in the breakdown. Once every finished month is closed, the line ends at the
Overview's saved surplus less its debt, plus what closing the current month now would add.

A one-off boost added for a later month shows too, before forecasts start: the charts then run on to
that month, marked "(planned)". Its surplus bar holds only what is in the surplus for it already (its
one-off boosts and any boosts), its spending column stays empty, and the running total counts it.

Once an interest rate is set, or interest has been charged, the surplus chart counts each month's
interest in its result, and a 4th chart, **Interest on debt**, follows it. It has two lines: the
interest of the past 12 months (red) and all interest so far (the text colour). Until interest is
more than a year old they are one line. Closed months show what they were charged. Months not
closed yet, the current one included, show what closing them now would charge at today's rate, with
hollow dots. A month's breakdown names its interest and rate.

## Data, backup and privacy

- **No account and no server.** The app has no internet permission. All data is on the phone.
- **Backup:** Settings → *Back up now* opens the system file picker. Choose Google Drive (the
  Drive app must be installed and signed in) or a folder on the phone. Each backup is a new dated
  JSON file containing all data and the currency.
  - Backup files are **not encrypted**. They hold your full spending history, so keep them as
    private as the phone.
- **Restore:** Settings → *Restore*. The file is checked completely (format, version, checksum,
  every reference) before anything changes.
  - Restoring **replaces** all data; it never merges.
  - The previous data is kept privately on the phone, so *Undo restore* can put it back until
    the next restore.
  - A backup from a newer app version is refused. Older backups still restore.
- **Reminder:** Overview reminds you to back up when you have data and no backup in 30 days.
- **Android's own backup:** Google's cloud backup carries nothing. A device-to-device transfer
  (setting up a new phone from the old one) carries the data over.

## Database changes and recovery

- The Room schema is exported to `app/schemas/`. Each schema change needs an explicit migration
  in `BudzetsDatabase.MIGRATIONS` and a test in `MigrationTest`.
- There is deliberately no destructive fallback. A missing migration makes the app fail to open
  rather than wipe data. The fix is to ship the migration; clearing app data would delete the
  user's records.
- If the backup format changes, raise `BackupCodec.SCHEMA_VERSION` and keep reading older files
  by upgrading them in `BackupCodec.decode`.
- **Recovery during development:** use the app's own backup (Settings), or copy the database
  from a debug build:

  ```sh
  for f in budzets.db budzets.db-wal budzets.db-shm; do
    adb exec-out run-as lv.kristapsbe.budzets cat databases/$f > $f
  done
  ```

  Copy all three files together. Recent changes may still be in the `-wal` file; SQLite
  merges them when it opens the copy.

## Known limitations

- **One currency.** Amounts are never converted. Once there is data, you can only switch to a
  currency with the same number of decimals.
- **No automatic backups.** With Drive, "Backup saved" means Drive accepted the file; it
  uploads it in the background.
- **Restore and currency:** a restore sets the currency just after replacing the data, not in
  the same transaction.
- **Widget:**
  - After *Force stop* in Android settings, the widget's buttons do nothing and the day stops
    rolling over until the app is opened again, because Android cancels the app's pending actions.
  - A widget showing the moment midnight passes keeps yesterday's "days left" and daily amount
    until the next change.
  - Nothing the widget does wakes the phone. Overnight it keeps yesterday's "days left" and daily
    amount until the phone wakes, then catches up within about 30 s.
- **Language:** English and Latvian. The app follows the device's language, and on Android 13+
  Settings > Apps > Budzets > Language can override it. There is no language setting in the app.
  Category names are the user's own data, so they don't change with the language.

## License

MIT; see [LICENSE](LICENSE).
