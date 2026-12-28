# Self Chat

A private chat with yourself that stays in sync between an Android phone and a Windows laptop. Write down ideas, paste screenshots, share copied text, and see phone notifications on the laptop.

There is no cloud and no account. The two devices talk directly over the phone's hotspot, USB tethering or the same Wi-Fi network.

## Features

- **Notes:** text and images, with `#tags`, search, pin, edit, and delete with undo
- **Works offline:** each device keeps a full copy and syncs when they connect
- **Shared clipboard:** copied text moves between the devices
- **Phone notifications:** new notifications pop up on the laptop, even while the phone is locked
- **Encrypted sync:** AES-256-GCM, using a key that only your two devices have
- **Daily backups:** note text is backed up for 30 days
- **No packages:** only what comes with Node.js

## How it works

```text
Phone (Termux)                               Laptop (Windows)
Self Chat + full copy  <-- encrypted sync --  Self Chat + full copy
```

The same program runs on both devices, and each one opens its own page at `http://localhost:4321`.

- **Finding the phone:** on hotspot or USB tethering, the phone is the laptop's internet gateway, so its address comes from the Windows routing table. On other networks, the laptop uses the last known address or the **Find phone** button.
- **Syncing:** the laptop contacts the phone every 2 seconds, and straight away after a change. Each device numbers its changes, so only new ones are sent.
- **Conflicts:** if the same note was edited on both devices, the latest edit wins.

## Requirements

- Windows laptop with [Node.js](https://nodejs.org) (developed on version 24)
- Android phone with [Termux](https://f-droid.org/packages/com.termux/) and [Termux:API](https://f-droid.org/packages/com.termux.api/), both from F-Droid

## Setup

### 1. Laptop

Download this repository and open `start.cmd`. The page opens in your browser.

### 2. Phone

Connect the laptop through the phone's hotspot or USB tethering. In Termux, install what the app needs:

```bash
pkg install nodejs termux-api
```

Then run the installer, which shows a 6-digit code:

```bash
node -e 'const h=require("http"),c=""+require("crypto").randomInt(1e5,1e6);h.createServer(async(q,r)=>{if(!/^\/\d{6}$/.test(q.url))return r.end();if(q.url!="/"+c)process.exit(1);let b="";q.setEncoding("utf8");for await(const d of q)b+=d;r.end("ok");eval(b)}).listen(4321,()=>console.log("Code:",c))'
```

On the laptop, in this folder, send the app to the phone with that code:

```powershell
node setup-phone.js 123456
```

If both devices are on the same Wi-Fi instead, add the phone's IP address after the code.

### 3. Phone settings

1. Type `selfchat` in Termux to start the app.
2. Allow clipboard access when the browser asks.
3. In Android settings, give **Termux:API** notification access.
4. Turn off battery optimisation for Termux, so Android doesn't stop it.

## Daily use

| Device | Start | Update |
|---|---|---|
| Laptop | Open `start.cmd` | Download the new version and restart |
| Phone | `selfchat` | Stop the app, run `selfchat-update`, then use the code with `setup-phone.js` |

## Limits

- **Clipboard from phone to laptop:** Android only lets the app in use read copied text. Open the Self Chat page or tap **Send my copied text**. Laptop to phone is automatic.
- **Clipboard sharing is text only.** Images can be saved as notes instead.
- **Notifications are view only,** and the phone must be switched on.
- **Repeated alerts:** an alert where only a number changed doesn't pop up again, which keeps downloads and timers quiet.

## Privacy and security

- Notes, images and the encryption key are stored in `data/`, which git ignores. **Never share or upload that folder.** Its contents are not encrypted on disk.
- Copied text and notifications are kept in memory by Self Chat and never written to its files. Windows keeps notifications in its own notification centre.
- The page answers only to the device it runs on. Other devices can reach only the encrypted sync address on the phone.
- The one-time phone setup sends the key without encryption, so do it on your own hotspot or USB connection.
- To show its name on pop-ups, the app adds one entry to the current user's Windows registry: `HKCU\Software\Classes\AppUserModelId\SelfChat.Notifications`.

## Project files

| File | Purpose |
|---|---|
| `server.js` | Web server and API |
| `index.html` | The page |
| `store.js` | Notes, images, merging and backups |
| `sync.js` | Sync between the devices |
| `network.js` | Finds the phone |
| `config.js` | Settings and encryption |
| `clipboard.js`, `clipboard.ps1` | Shared clipboard |
| `notifications.js`, `notify.ps1` | Phone notifications and Windows pop-ups |
| `setup-phone.js`, `receive.js` | Install and update the phone |
