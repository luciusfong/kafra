# Kafra

Kafra is a personal Android app for tracking money across Malaysian and international accounts, following the news and planning your day. Your records stay on your device. You can start with a single balance and use the app without signing in.

## Add your first account

Open **Wealth → Accounts**, choose an institution and tap **Enter account manually**. Give the account a name, select its currency and enter the balance as of a specific date. Use **Update** on that account to record the next balance. Two dated balances give you a history chart.

| Institution | How to update it |
| --- | --- |
| IBKR and moomoo | [Connect a read-only account](BROKERS.md) for cash, holdings, reported gains and total value, or enter them manually. |
| CIMB, Maybank accounts shown in MAE and TNG eWallet | [Import a statement](docs/statements.md) from your phone or find a Gmail attachment from an approved sender. |
| Wise | Import a statement for each currency balance. Use a separate name for each jar in the same currency. |
| Public Mutual | Enter fund units and NAV under **Funds**, or record a dated total. |

**Balances determine net worth. Transactions determine cash flow.** A brokerage total already includes its positions and cash. On a statement import, enable **Save closing balance** to update net worth. In **Activity**, review spending categories and mark transfers between your own accounts to exclude them from income and expenses.

**Overview** shows asset allocation, income, expenses and savings. MYR totals use the latest available Bank Negara Malaysia rates across the chart, including past dates. Missing rates leave the corresponding amounts out of totals. The net worth change includes deposits and withdrawals, so it cannot measure investment performance on its own. Tap refresh to update rates and connected brokers.

Open **Wealth → Overview** to [track Claude, Gemini and ChatGPT usage and billing](AI.md). Keep monthly subscription and API charges separate. AI records never create extra bank transactions.

## Plan

Open **Wealth → Plan**.

- **Bills** repeat monthly, quarterly or yearly. Kafra reminds you at 9 AM on the due day and up to a week before. Marking a bill as paid moves it to the next due date. It does not add a transaction.
- **Cash after bills** subtracts unpaid bills for the next 30 days from your bank and wallet balances. Investments are not counted.
- **Budgets** are monthly MYR limits by category, compared with the transactions in Activity.
- **Debts** are dated amounts owed. They reduce net worth from their first date. Add a payment and an effective yearly rate to estimate the payoff date.
- **Goals** track a typed amount or one linked account, and show how much to set aside each month.

## Claims

Open **Wealth → Claims** to record work trips, mileage, per diem and receipts. Both the first and last day of a trip count towards per diem, and a day shared by two trips counts once. Set your rates under **Rates and details**. Export a claim as a CSV file, then mark it as submitted and paid. Claims do not change your net worth or transactions.

## Quick add widget

Long-press the home screen, choose **Widgets → Kafra** and add **Kafra quick add**. It has two buttons, for a transaction and a task, and never shows your data. If app lock is on, Kafra asks you to unlock first.

## Discover and Today

- **Discover → News** groups Malaysian, world, market, business and technology headlines. The Portfolio filter matches holdings against headlines on the phone. Tap a story to read the original or bookmark it for later.
- **Discover → Podcasts** starts with Global News Podcast and Planet Money. Search Apple Podcasts or add an HTTPS feed. Stream episodes in the background, change speed, queue the next show and resume where you stopped. Episodes outside the commute downloads require a connection to stream.
- **Discover → Start commute** plays the latest headlines aloud, then unheard episodes that fit your drive. Tap **Adjust** to change the 30-minute default. On Wi-Fi, Kafra downloads enough episodes for the way there and back. The next button on a car or headset skips to the next item.
- **Today** brings together yesterday’s spending, bills due this week, budgets you have exceeded, account updates, headlines and your agenda. Tap **Add task** for priorities, recurring tasks and reminders. Use the bell to enable notifications or change the default 7 AM Malaysia time briefing. Android may delay alerts to conserve battery.
- **Today → Journal** drafts each day from finished tasks, calendar events and spending, ready for your own notes. Use the agenda date to write about an earlier day. Turn on the evening reminder from the bell.
- **Weekly review** compares tasks, spending, budgets, goals, upcoming bills and journal entries from Monday to Sunday.
- **Today → Inbox → Google** optionally connects [Google Calendar and Gmail](GOOGLE.md) with read access. Turn a message into a task or draft a reply for review in Gmail. Supported devices can generate summaries and drafts locally with Gemini Nano. Other devices can use excerpts and templates.

## Protect and move your data

The eye icon hides sensitive details. For access control, enable biometric locking in **Settings**. Kafra encrypts its local Room database with SQLCipher and protects the database key through Android Keystore. Android automatic backup is disabled. The app contacts connected providers, news and podcast sources, and the exchange-rate service directly.

**Back up before uninstalling or changing phones.** Go to **Settings → Encrypted backup → Export**, enter a unique password of at least 10 characters and save the `.kafra` file somewhere private outside the app. Passwords cannot be recovered. Keep backups, statements, signing keys and credentials out of the public repository.

To restore, choose **Restore**, confirm replacement, enter the password and select the file. This replaces the ledger, plan, journal, claims, AI records, planner, subscriptions, saved items and listening state. The backup excludes provider credentials, email and calendar caches. Reconnect Google after restoring. On a new phone, reconnect your brokers too.

## Install or build

Kafra requires Android 8.0 or later. For development, download a debug APK artifact from a successful [GitHub Actions run](https://github.com/luciusfong/kafra/actions) or build locally. Use JDK 21, Android SDK Platform 36 and Build Tools 35.0.0. Set `ANDROID_HOME` or configure the SDK in Android Studio. Run the tests and build a debug APK from the repository root.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk` on your device. Debug and release builds have separate data. Temporary CI debug signing keys can change between runs. For a phone you use daily, keep a stable signing key so Android can install future updates over the same app.

For signed release builds on `main`, configure GitHub Actions secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Keep a secure copy of the keystore and register its certificate for [Google access](GOOGLE.md).

## Third-party resources

The bundled DM Sans and Newsreader fonts use the SIL Open Font License. The selected extended icon sources under `app/src/main/java/androidx` are unmodified AndroidX Material Icons 1.7.8 files from the Android Open Source Project, distributed under Apache 2.0. Shipping just the icons in use keeps the APK smaller. See [licenses](licenses/).
