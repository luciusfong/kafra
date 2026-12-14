# Google services on Android

Kafra works without a Google account. Gmail and Calendar connections are optional and independent. The app makes read-only Google API requests directly from Android through [Google Identity Services](https://developers.google.com/identity/authorization/android). A Google account connected to ChatGPT does not grant Kafra access.

## Configure a personal build

1. In [Google Cloud Console](https://console.cloud.google.com/), create or select your own project. Enable the **Gmail API** and **Google Calendar API**.
2. Under **Google Auth Platform**, configure Branding and Audience. For an external project in testing, add your Google account as a test user. Add the scopes below in Data Access for the services you plan to use.
3. Open Clients and create an **Android** OAuth client. Register the exact application ID and signing certificate SHA-1 from the installed APK. Use `com.zlhng.kafra` for a release build or `com.zlhng.kafra.debug` for a debug build. Obtain the fingerprint with `apksigner verify --print-certs Kafra.apk` from Android SDK Build Tools. Each package and signing certificate combination requires its own Android client. Local machines and temporary CI debug builds can use different signing keys.
4. On an Android device with Google Play services, open **Today → Inbox → Google**. Choose Gmail or Calendar, select the account and approve read access. Repeat to enable the other service. Use **Refresh now** to check access. No client secret, JSON credentials file or web server is needed.

| OAuth scope | What Kafra uses it for |
|---|---|
| `https://www.googleapis.com/auth/userinfo.email` | Display the chosen account and verify its identity during automatic refresh |
| `https://www.googleapis.com/auth/gmail.readonly` | Prioritize incoming mail, read selected conversations and find user-requested statement attachments |
| `https://www.googleapis.com/auth/calendar.events.readonly` | Display primary calendar events, including recurring appointments |

[Google classifies Gmail read access as restricted](https://developers.google.com/workspace/gmail/api/auth/scopes). Testing grants may expire and require renewed consent. A personal project may show a warning. Review [Google’s verification requirements](https://developers.google.com/identity/protocols/oauth2/production-readiness/restricted-scope-verification) before distributing to other users. For repeated connection errors, check that the signing fingerprint, application ID, APIs and test user match the installed app.

## Data and controls

- **Today** combines primary calendar appointments with local tasks in Malaysia time. The encrypted device cache retains up to seven viewed days and the latest inbox snapshot. Daily background refresh never opens a consent dialog. If it fails, the last successful results stay visible with a warning.
- **Inbox** checks up to 20 recent inbox messages from the past 30 days, excluding promotions. It groups by conversation and prioritizes Gmail stars, action phrases, unread messages and important labels. Select an item to start a task, use a template or request a summary or draft.
- **Email assistant** fetches a selected thread on demand. It uses plain-text excerpts or Gmail snippets from the last six messages. [Gemini Nano through ML Kit](https://developers.google.com/ml-kit/genai) runs on supported devices in the foreground. A model download may be offered. Excerpts and templates remain usable if the model is unavailable. Review generated text. **Review in Gmail** opens a new prefilled compose window addressed to the sender. Select the desired sending account, verify the address and send only from Gmail.
- **Statement imports** search only when requested, filter by exact sender address or domain and list up to 30 recent matching PDF or CSV attachments. Only the selected file is downloaded, up to 10 MiB. An email sender field can be forged. Check the source, amounts and dates before import.
- **Disconnect** stops future updates and clears the corresponding Google cache. Revoke OAuth access separately in [Google Account connections](https://myaccount.google.com/connections). Explicitly imported ledger entries and tasks are separate local records. The encrypted backup excludes the Google cache and OAuth credentials.
