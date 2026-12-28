# Self Chat

A private chat with yourself that stays in sync between an Android phone and a Windows laptop. Write down ideas, paste screenshots, share copied text, and see phone notifications on the laptop.

There is no cloud and no account. The two devices talk directly over the phone's hotspot, USB tethering or the same Wi-Fi network.

## Features

- **Notes:** text and images, with `#tags`, search, pin, edit, and delete with undo
- **Works offline:** each device keeps a full copy and syncs when they connect
- **Shared clipboard:** copied text moves between the devices
- **File sharing:** send files of any type both ways. They arrive in `Downloads/Self Chat`, and interrupted transfers carry on where they stopped
- **Phone notifications:** new notifications pop up on the laptop, even while the phone is locked
- **Encrypted sync:** AES-256-GCM, using a key that only your two devices have
- **Daily backups:** note text is backed up for 30 days
- **No packages:** only what comes with Node.js

## How it works

```text
Phone (Android app)                          Laptop (Windows app)
Self Chat + full copy  <-- encrypted sync --  Self Chat + full copy
```

Each app runs a small server and shows the same page, `index.html`, from `http://localhost:4321` on its own device. The laptop side is Node.js and the phone side is Kotlin.

- **Finding the phone:** on hotspot or USB tethering, the phone is the laptop's internet gateway, so its address comes from the Windows routing table. On other networks, the laptop uses the last known address or the **Find phone** button.
- **Syncing:** the laptop contacts the phone every 2 seconds, and straight away after a change. Each device numbers its changes, so only new ones are sent.
- **Files:** sent in encrypted 4 MB pieces, separately from notes, so a big file doesn't hold up syncing.
- **Conflicts:** if the same note was edited on both devices, the latest edit wins.

## Requirements

- Windows laptop with [Node.js](https://nodejs.org) (developed on version 24)
- Android 11 or newer

## Setup

### 1. Laptop

Download this repository and run `install.cmd`. It builds `Self Chat.exe` with the compiler that comes with Windows and adds a desktop shortcut.

Open **Self Chat** from the desktop. Closing the window leaves it running in the system tray, so sync, clipboard and notifications keep working. To stop it, right-click the tray icon and choose **Quit**.

If something goes wrong, quit the app and run `start.cmd` to see any errors.

### 2. Phone

1. Build `SelfChat.apk` (see below), copy it to the phone and open it to install. Android will ask you to allow installing from that app.
2. Connect the laptop to the phone's hotspot or USB tethering. The same Wi-Fi network works too.
3. Open Self Chat on both. On the laptop, press **Pair phone** and enter the 6-digit code shown on the phone.
4. On the phone, allow the two permissions the app asks for: running in the background, and notification access. If notification access is greyed out, open the app's **App info**, tap the three dots and choose **Allow restricted settings**.

### Building the Android app

You need JDK 21, Gradle and the Android SDK (platform 36, build tools 36.0.0). `android/build.cmd` expects them in `jdk`, `gradle` and `sdk` inside `D:\AndroidTools`, or in the folder set in `ANDROID_TOOLS`. It creates `SelfChat.apk`.

The app is signed with your own computer's debug key. Keep building on the same computer, because Android only installs updates signed with the same key.

## Daily use

| Device | Start | Update |
|---|---|---|
| Laptop | Open **Self Chat** from the desktop | Quit from the tray, download the new version, run `install.cmd` |
| Phone | Open **Self Chat** | Install the new `SelfChat.apk` over the old one |

### Sending files

- **From the laptop:** press **File**, or drop files onto the window. Dropped pictures are added to a note instead.
- **From the phone:** press **File**, or choose **Self Chat** in any app's Share menu. Shared links and text are saved as notes.

## Limits

- **Clipboard from phone to laptop:** Android only lets the app on screen read copied text. Select text and choose **Send to laptop** from the menu, or open Self Chat after copying. Laptop to phone is automatic.
- **Clipboard sharing is text only.** Images can be saved as notes instead.
- **Files need free space:** a copy is kept on the sending device until the other one has the file.
- **Notifications are view only,** and the phone must be switched on.
- **Repeated alerts:** an alert where only a number changed doesn't pop up again, which keeps downloads and timers quiet.

## Privacy and security

- Notes, images and the encryption key are stored in `data/`, which git ignores. **Never share or upload that folder.** Its contents are not encrypted on disk.
- Copied text and notifications are kept in memory by Self Chat and never written to its files. Windows keeps notifications in its own notification centre.
- The page answers only to the device it runs on. Other devices can reach only the encrypted sync address on the phone.
- Pairing encrypts the key, but it can't stop an attacker who actively intercepts your network, so pair on your own hotspot or USB connection.
- On the phone, other apps can't open the page or read the notes through localhost.
- To show its name on pop-ups, the app adds one entry to the current user's Windows registry: `HKCU\Software\Classes\AppUserModelId\SelfChat.Notifications`.

## Project files

| File | Purpose |
|---|---|
| `windows/` | Windows app, icon and build script |
| `android/` | Android app |
| `server.js` | Web server and API |
| `index.html` | The page |
| `store.js` | Notes, images, merging and backups |
| `sync.js` | Sync between the devices |
| `network.js` | Finds the phone |
| `config.js` | Settings and encryption |
| `files.js` | File transfers |
| `clipboard.js`, `clipboard.ps1` | Shared clipboard |
| `notifications.js`, `notify.ps1` | Phone notifications and Windows pop-ups |
| `setup-phone.js`, `receive.js` | Older phone version that runs in Termux |
