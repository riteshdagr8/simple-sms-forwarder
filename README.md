# Simple SMS forwarder

A minimal sideloaded Android app that forwards incoming **SMS**, **MMS** (with attachments) and,
best effort, **RCS** messages from Google Messages to an email address of your choice, using a
Gmail account (SMTP with an App Password).

It runs **alongside Google Messages**: Google Messages stays your default SMS app. No default-app
switch, no inbox.

## Features

- Forwards incoming SMS, including multipart messages
- Forwards MMS downloaded by Google Messages, with photos/video/audio/vCard attachments
- Best-effort RCS capture via Google Messages notifications (text only, see limitations)
- Email is sent through `smtp.gmail.com:465` (SSL) using a Gmail App Password
- Configurable in-app: Gmail address, App Password, destination address
- "Send test email" button to verify settings
- Only messages received after forwarding is switched on are forwarded; incoming only
- Persistent retry queue: failed sends retry when the network is back (every 15 min, and on boot),
  up to 12 attempts; permanent failures (bad password, rejected address) stop immediately
- On-device forwarding log (last 200 messages: sent / pending / failed with error)
- App Password is encrypted with an AES-256-GCM key in the Android Keystore; never stored in plain text

## Project structure

```
simple-sms-forwarder/
├── app/src/main/java/com/example/smsmail/
│   ├── App.kt, MainActivity.kt     # Compose UI: permissions, settings, queue, log
│   ├── data/                       # Models, settings (Store), encrypted password (SecretStore),
│   │                               # queue (QueueStore), log (MessageLog), SeenIds
│   ├── sms/
│   │   ├── SmsReceiver.kt          # SMS_RECEIVED broadcast
│   │   ├── MmsReceiver.kt          # WAP push -> triggers MMS scan
│   │   ├── MmsScanner.kt           # reads downloaded MMS from the system MMS provider
│   │   ├── SmsNotificationListener.kt  # best-effort RCS capture from Google Messages notifications
│   │   └── Capture.kt              # dedupe, queue, log, formatting helpers
│   └── forward/
│       ├── Mailer.kt               # JavaMail Gmail SMTP sender
│       ├── Forwarder.kt            # drains the queue, sends test email
│       ├── ForwardScheduler.kt     # WorkManager jobs (send now, periodic retry + MMS scan)
│       └── BootReceiver.kt         # reschedule after reboot / app update
└── app/src/main/AndroidManifest.xml
```

## Build

Requirements: JDK 17+ (Android Studio's bundled JBR works) and the Android SDK (platform 34,
build-tools 34.0.0). `local.properties` in this folder already points at `C:\tools\android-sdk`.

From this folder in PowerShell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
```

The APK is written to `app\build\outputs\apk\debug\app-debug.apk`.

You can also open the folder in Android Studio and use **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.

## Install (sideload)

1. On the phone, enable **Developer options → USB debugging**.
2. Connect the phone and run:

   ```powershell
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

   (Or copy the APK to the phone and open it, allowing install from unknown sources.)

## Setup on the phone

1. **Create a Gmail App Password** (needs 2-Step Verification enabled on the Google account):
   go to <https://myaccount.google.com/apppasswords>, create an app password (e.g. name it
   "SMS forwarder"), and copy the 16-character password. Workspace / Advanced Protection accounts
   may not allow App Passwords.
2. Open **Simple SMS forwarder**.
3. **Grant SMS permission** — tap "Grant SMS permission" and allow SMS. This covers
   RECEIVE_SMS, READ_SMS, RECEIVE_MMS and RECEIVE_WAP_PUSH.
4. **Notification access (for RCS)** — tap "Open notification access settings" and enable
   "Simple SMS forwarder (RCS capture)".
5. **Disable battery optimization** — tap the button and allow. This keeps forwarding reliable
   in the background.
6. Under **Email settings** enter:
   - Gmail address (the account that sends the email; also the From address)
   - Gmail App Password
   - Destination email address
   Then tap **Save**, then **Send test email** and confirm the test arrives.
7. Turn **Forwarding enabled** on. From this moment, new incoming messages are forwarded.

Keep **Google Messages as the default SMS app**. Do not make this app the default SMS app.

## What the emails look like

- Subject: `[SMS] +14165550123`, `[MMS] +14165550123`, or `[RCS] Contact name`
- Body:

  ```
  Type: SMS
  From: +14165550123
  Received: 2026-12-22 14:05:11
  SIM: SIM 1

  Message text here
  ```

- MMS attachments are attached to the email (up to 20 MB per attachment). The `Attachments:` line
  in the body lists their names.
- The email's sent date is set to the message's timestamp, so Gmail orders it by when the message
  arrived.

## Limitations and notes

- **SMS** is captured directly from the system SMS broadcast; it works with any default SMS app.
- **MMS** is captured by reading the MMS that Google Messages downloaded into the system MMS
  provider. It relies on Google Messages auto-downloading MMS (the default on most phones;
  check Google Messages → Settings → MMS). Scans run on WAP push, after reboot, on app update,
  when you enable forwarding, and every 15 minutes, so a late download is still picked up.
  On some carriers/devices WAP push is only delivered to the default SMS app; the periodic scan
  is the fallback for that.
- **RCS** is not exposed by Android's SMS/MMS APIs, so RCS is captured from Google Messages
  notifications. Consequences:
  - Text only — no RCS attachments.
  - Only works while notifications are enabled for Google Messages and the chat is not
    muted/suppressed.
  - The sender shown is whatever Google Messages puts in the notification title: usually the
    contact name, or the phone number if the sender is not in your contacts (the app does not
    request contacts permission).
  - SMS/MMS notifications are ignored here because the SMS/MMS paths already captured them.
- **Phone number only**: the app does not request contacts permission, so SMS/MMS senders are
  shown as the number the carrier reports.
- **Only messages after setup**: the "forwarding since" timestamp is reset each time you turn
  forwarding on.
- **Retries**: a message that fails because of a network problem stays pending and is retried
  (immediately when connectivity returns if WorkManager schedules it, and every 15 minutes)
  up to 12 attempts. Authentication failures, rejected recipients and other permanent SMTP 5xx
  errors are marked failed and not retried.
- **Background**: there is no persistent foreground notification. WorkManager jobs run when
  the phone is online. On aggressive OEM battery managers (Xiaomi, Samsung, Huawei, etc.) also
  allow autostart / "no restrictions" for the app in system settings if forwarding stops.
- **Gmail sending limits**: Gmail accounts can send roughly 500 emails per day (more for
  Workspace). One email is sent per forwarded message.
- **Not on Google Play**: READ_SMS/RECEIVE_SMS are restricted on Play unless the app is the
  default SMS handler. This is a personal sideload build (debug-signed).

## Permissions used

| Permission | Why |
|---|---|
| RECEIVE_SMS, READ_SMS | Receive incoming SMS; read MMS downloaded by Google Messages |
| RECEIVE_MMS, RECEIVE_WAP_PUSH | Be notified of incoming MMS |
| INTERNET, ACCESS_NETWORK_STATE | Send email via Gmail SMTP; wait for connectivity |
| RECEIVE_BOOT_COMPLETED | Reschedule retries and MMS scan after reboot |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | Ask to be exempt from battery optimization |
| WAKE_LOCK | WorkManager keeps the CPU awake while sending |
| Notification listener access | Read Google Messages notifications for RCS capture |
