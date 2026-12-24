# Bit Pirate Companion Workbench

Android companion for ESP32-S3 Super Mini boards with 4 MB flash. The custom firmware is based on [ESP32 Bit Pirate](https://github.com/geo-tp/ESP32-Bit-Pirate) v1.9. Other boards can use the existing USB and Wi-Fi terminal where supported.

## Connect

- **USB** uses Android USB host permission and 115200 baud by default.
- **Wi-Fi** connects to the firmware Web CLI at `/ws`. The firmware must be in WiFi Hotspot or WiFi Connect mode. The WebSocket is unencrypted. Only status and help requests are allowed. Use a trusted network.
- **BLE** requires the custom firmware. Start the board in USB Serial terminal mode, connect over USB and send `companion on`. Note the six-digit code shown on USB. In the app select BLE, find the board and enter the code in Android's pairing dialog. Send `companion off` to stop BLE. Pairing uses authenticated encryption. BLE and the firmware's own Bluetooth mode cannot run together.

The terminal remains visible when switching transports. Disconnect before selecting another transport. Optional Wi-Fi retries are in Settings. Commands are never automatically replayed.

## Workbench

- A home-screen widget opens the app and shows the last connection event. Settings can enable firmware completion notifications.
- **Device** requests `companion info` at the main CLI prompt and displays chip, flash, memory, uptime, firmware and MAC. Optional refresh runs every 10 seconds while the dashboard is open at a recognized main prompt.
- **Profiles** remembers addresses and board IDs, supports JSON import/export and QR sharing and scanning. Profiles exclude passwords.
- **Commands** searches and pins common commands. Selecting one prepares it for review in the terminal.
- **Firmware** includes reference hashes for the 4 MB S3 build, image inspection and a USB firmware manager.
- **History** shows connection events for the current session.
- **Scripts** supports editable CLI scripts and caching official Python examples for offline export. Python examples require their own runtime and dependencies.

Connect via USB to change credentials. Settings can save a startup hotspot on the custom firmware. Restart and select WiFi Hotspot to apply it. Password setup output is hidden until resumed.

## USB firmware manager

Disconnect the terminal, enter ROM download mode by holding BOOT while resetting, and open Workbench → Firmware → Open USB firmware manager. Select the board and save a full flash backup. The app reopens the file and binds the verified backup to this board and app installation. Keep this file private. Restores require a matching backup record, so retain a separate copy for computer recovery after reinstalling the app.

Select a trusted build manifest and the corresponding bootloader, partition and application files. The manager checks their hashes, roles, revision and installed layout before requesting confirmation. Normal updates write only the application and verify it by readback. Secure boot and encrypted devices are unsupported. Keep USB connected until completion. Backups and writes continue if you leave the app, and a notification shows while they run. After an interruption reconnect in ROM mode and check the board before retrying.

Community exports are ZIP archives containing firmware.bin, partitions.bin and layout.json. These are for inspection and transfer. The USB manager requires a separate board-specific manifest and bootloader.

The reference manifest and SHA-256 hashes are in `app/src/main/assets/workbench-s3-4mb/manifest.json`. They match only the original Workbench 1.9 files, not later firmware source or your own builds. Firmware source is in `firmware/bit-pirate`. The native USB transport is adapted from the local ESP Flasher project and uses its esp-serial-flasher checkout.

## Build

Install JDK 17, Android SDK 37, NDK 28.2.13676358 and CMake 3.22.1. Clone with submodules or run `git submodule update --init --recursive` to obtain the pinned native flasher library.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Build the firmware from `firmware/bit-pirate` with `py -3.10 -m platformio run -e s3-supermini`. The matching artifacts are in `.pio/build/s3-supermini`. Each build also writes `workbench-manifest.json` there. Builds embed their build time, so copy that manifest to the phone with the three `.bin` files and select it with **Choose local build manifest**.

## Recovery with a computer

If the board does not boot, hold BOOT while resetting to enter ROM mode. Use esptool with the correct port and the board's own full backup:

```powershell
python -m esptool --chip esp32s3 --port COM8 write-flash --flash-size 4MB 0x0 backup.bin
```


## Credits and licenses

- [ESP32 Bit Pirate](https://github.com/geo-tp/ESP32-Bit-Pirate) by geo-tp, MIT. The firmware source is a modified build of v1.9. Its upstream license is retained in `firmware/bit-pirate/LICENSE`.
- [ESP Flasher](https://github.com/Dzarda7/esp-flasher-android) by Jaroslav Burian, MIT. Adapted Android USB transport retains its notice in `app/src/main/cpp/LICENSE-flasher.txt`.
- [Espressif esp-serial-flasher](https://github.com/espressif/esp-serial-flasher), Apache-2.0, included as a pinned submodule.
- Roboto is distributed under the SIL Open Font License in `app/src/main/assets/licenses/Roboto-OFL.txt`.
- Other firmware dependencies retain their respective licenses.

## Community firmware

Browse the Community section in the firmware library. Submit a release or follow the build guide at [ESP32 Community Firmware](https://github.com/l3ad3r1/esp32-community-firmware). Listings require a signed release after maintainer review. The app verifies the signature, rejects expired or older releases, caches the last valid catalog for up to 90 days from signing, and checks the downloaded application and partition hashes. Refresh before use to pick up withdrawals. Hardware compatibility still requires testing.

## Build variants

Run ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDeviceTest for local checks with JDK 21. The deviceTest APK disables debugging but uses the local debug signing key for in-place development upgrades. Keep that key local. For distribution use assembleRelease with ANDROID_KEYSTORE, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD set via a secure environment. Without them release output is unsigned.
