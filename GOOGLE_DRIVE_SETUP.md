# Google Drive backup — OAuth setup

The app backs up all receipts to the user's Google Drive as
`My Drive/Receipts backups/receipts_backup.json`, re-uploading the full list every time a
receipt is saved or deleted. It authenticates with the Google Identity **Authorization API**
(`play-services-auth`) using the `https://www.googleapis.com/auth/drive.file` scope, which only
grants access to files the app itself creates — never the rest of the user's Drive.

No client ID, API key, or `google-services.json` goes into the app. Google Play services matches
the app to your Cloud project by its **package name + signing certificate SHA-1**, so all setup
happens in the Google Cloud Console.

## 1. Pick a Google Cloud project

Use any project you own — the one that holds the Gemini API key works fine.
Open <https://console.cloud.google.com/> and select it in the top bar.

## 2. Enable the Google Drive API

1. Go to **APIs & Services → Library** (or <https://console.cloud.google.com/apis/library>).
2. Search for **Google Drive API** and click **Enable**.

## 3. Configure the OAuth consent screen

1. Go to **APIs & Services → OAuth consent screen** (on newer consoles this lives under
   **Google Auth Platform → Branding/Audience**).
2. If asked for a user type, choose **External** (unless you have a Workspace org and only
   org accounts will use the app — then **Internal** skips the test-user step).
3. Fill in the minimum: app name (e.g. `Receipts OCR`), user support email, developer email.
   Save through the remaining steps; no logo or extra scopes are required.
4. While the app's **Publishing status** is *Testing*, only listed test users can sign in:
   under **Audience → Test users**, add the Google account(s) that will use the app
   (e.g. your own Gmail address).

> You do **not** need to add the Drive scope on the consent screen for testing — the app
> requests `drive.file` at runtime and Google shows it in the consent dialog automatically.

## 4. Get the app's signing SHA-1

From the repo root:

```powershell
.\gradlew.bat signingReport
```

Find the `Variant: debug` block and copy the `SHA1:` value. (Equivalently:
`keytool -list -v -keystore %USERPROFILE%\.android\debug.keystore -alias androiddebugkey -storepass android`.)

For a release build, repeat later with your release keystore's SHA-1 — each signing
certificate needs its own OAuth client.

## 5. Create the Android OAuth client

1. Go to **APIs & Services → Credentials → Create credentials → OAuth client ID**.
2. Application type: **Android**.
3. Package name: `com.example.receiptsocr`
4. SHA-1 certificate fingerprint: the value from step 4.
5. Click **Create**. That's it — the resulting client ID is *not* pasted anywhere in the code;
   registering it is what lets Play services issue tokens to this app.

## 6. Use it in the app

1. Build and install the app on a device with Google Play services and a signed-in
   Google account (one of the test users from step 3).
2. On the dashboard, tap the **cloud icon** (top right, next to the calendar icon).
3. Pick the Google account and approve the *"See, edit, create and delete only the specific
   Google Drive files that you use with this app"* permission.
4. The app immediately creates `Receipts backups/receipts_backup.json` in My Drive and
   uploads every receipt. From then on, each saved or deleted receipt re-uploads the full list.
   The cloud icon shows the state: crossed-out = not connected, spinner = uploading,
   red = last backup failed (tap it to retry or disconnect).

## Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Consent screen never appears, connect silently fails | No Android OAuth client matching package + SHA-1 in the selected project (step 5), or the Drive API is not enabled (step 2). |
| `Error 403: access_denied` on the consent screen | App is in *Testing* and the chosen account isn't a **test user** (step 3.4). |
| `Drive request failed (HTTP 403)` after connecting | Google Drive API not enabled in the same project as the OAuth client. |
| Works on debug build, fails on release | The release certificate's SHA-1 needs its own OAuth Android client (step 4/5). |
| `Google Drive access expired. Reconnect from the dashboard.` | The grant was revoked (e.g. at <https://myaccount.google.com/permissions>) — tap the cloud icon and connect again. |

## Notes

- Tokens are short-lived and managed by Play services; the app stores no credentials, only a
  "backup enabled" flag plus the cached Drive folder/file IDs
  (`SharedPreferences` `drive_backup`, see `data/backup/DriveBackupManager.kt`).
- **Disconnect** in the cloud-icon dialog only stops future uploads; the folder and JSON file
  stay in Drive untouched.
- Because of the `drive.file` scope, the app cannot see a `Receipts backups` folder it didn't
  create. If you delete the app's data (or switch devices) it will create a fresh folder/file
  rather than reuse the old one.
