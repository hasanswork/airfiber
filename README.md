# Air Fiber

> **2026-12-21: the TV app has moved to [Air](https://github.com/hasanswork/air).**
> Air Receiver takes files *and* remote-control commands in one app and one service, and is
> lighter on small boxes. Install it on the TV in place of *Air Fiber for TV* (it offers to
> remove the old app; the two cannot run side by side, they use the same ports). The phone and
> Windows senders in this repository keep working against Air Receiver: press **Allow** once
> more on the TV. This repository stays as the home of the Windows sender.

Send files and folders over your home network to an Android TV box, from an Android phone or a
Windows PC. No cloud, no account, no cable: the devices only need to be on the same network.

| App | Folder | What it does |
|---|---|---|
| **Air Fiber for TV** (`app.airfiber.tv`) | `android/tv` | The receiver. Runs on Android TV / Google TV, driven with the remote. Saves into `Download/AirFiber`. |
| **Air Fiber for phone** (`app.airfiber.phone`) | `android/phone` | Sender. Pick files, or use *Share → Air Fiber* from any app. |
| **Air Fiber for Windows** | `windows` | Sender. Drag and drop, file and folder pickers, and *Send to → Air Fiber* in Explorer. The `.exe` is its own installer. |

Any other device (a Mac, an iPhone) can send from a browser: open the address the TV shows,
for example `http://192.168.1.50:47820`.

![The TV screen](docs/screenshots/tv-home.png)

## How it works

- The TV app runs a small HTTP server on port **47820** and answers discovery broadcasts on UDP
  **47821**. Senders find it by broadcast; if the network blocks broadcasts they try every address
  next to their own; you can also type the address the TV shows. Details: [docs/PROTOCOL.md](docs/PROTOCOL.md).
- The first time a device sends, the TV asks **Allow?** once and remembers the device.
- Files stream straight from the sender's disk to the TV's disk through 1 MB buffers; three files
  travel at once. A broken transfer continues where it stopped when you send the file again.
- The TV app keeps a foreground service and starts when the TV starts, so it receives while you
  watch something else.
- Each app shows the Wi-Fi band and link speed and warns when a device sits on 2.4 GHz.

## Using it

1. Install the TV app on the TV box and open it once. It shows the TV's name and address.
2. Install the phone app and/or run `AirFiber_Setup.exe` on the PC.
3. Open the sender: the TV appears under **Send to**. Choose files. On the first send, press
   **Allow** on the TV.
4. On the TV, press OK on a received file to **Open** it (video, picture…), **Install** it (`.apk`)
   or **Delete** it.

## Building

Everything builds on a Mac.

- **Android** (JDK 17+, Android SDK): `cd android && ./gradlew :tv:assembleRelease :phone:assembleRelease`.
  For release signing put a `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`,
  `keyPassword`) in `android/`; without it the debug key is used. Keep the same key, or updates
  will not install over the old app.
- **Windows** (Rust with the `x86_64-pc-windows-msvc` target and `cargo-xwin`):
  `windows/build_release.sh` writes `dist/AirFiber_Setup.exe`. The file installs itself when its
  name contains "setup"; installed, it is `%LOCALAPPDATA%\Programs\AirFiber\AirFiber.exe`.
- **Icons**: `art/icon.svg` is the source. `art/render.swift` turns it into PNGs and
  `art/make_res.py` packs the Windows icon resource.

## Testing

The sending code in `windows/src` also builds natively (`cargo build --release`) and has a
command line, used to test against the TV app in an emulator:

```
adb forward tcp:47820 tcp:47820
windows/target/release/airfiber --cli send 127.0.0.1:47820 some-file some-folder
```

What was checked for 1.0 is listed in [CHANGELOG.md](CHANGELOG.md).

## Limits

- Transfers are not encrypted: use it on a network you trust. The "allow" pass a sender shows is
  sent in the clear on that network.
- One direction only: to the TV.
- A TV box in deep standby may drop off the network; wake it first.
