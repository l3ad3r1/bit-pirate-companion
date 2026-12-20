# Bit Pirate Companion Workbench

Android companion for ESP32-S3 Super Mini boards with 4 MB flash. The custom firmware is based on [ESP32 Bit Pirate](https://github.com/geo-tp/ESP32-Bit-Pirate) v1.9. Other boards can use the existing USB and Wi-Fi terminal where supported.

## Connect

- **USB** uses Android USB host permission and 115200 baud by default.
- **Wi-Fi** connects to the firmware Web CLI at `/ws`. The firmware must be in WiFi Hotspot or WiFi Connect mode. The WebSocket is unencrypted, so use a trusted network.
- **BLE** requires the custom firmware. Start the board in USB Serial terminal mode, connect over USB and send `companion on`. Note the six-digit code shown on USB. In the app select BLE, find the board and enter the code in Android's pairing dialog. Send `companion off` to stop BLE. Pairing uses authenticated encryption. BLE and the firmware's own Bluetooth mode cannot run together.

The terminal remains visible when switching transports. Disconnect before selecting another transport. Optional Wi-Fi retries are in Settings. Commands are never automatically replayed.

## Workbench

- A home-screen widget opens the app and shows the last connection event. Settings can enable firmware completion notifications.
- **Device** requests `companion info` at the main CLI prompt and displays chip, flash, memory, uptime, firmware and MAC. Optional refresh runs every 10 seconds while the dashboard is open at a recognized main prompt.
- **Profiles** remembers addresses and board IDs, supports JSON import/export and QR sharing and scanning. Profiles exclude passwords.
- **Commands** searches and pins common commands. Selecting one prepares it for review in the terminal.
- **Firmware** includes the custom 4 MB S3 build, image inspection and a USB firmware manager.
- **History** shows connection events for the current session.
- **Scripts** supports editable CLI scripts and caching official Python examples for offline export. Python examples require their own runtime and dependencies.

Settings can save a startup hotspot on the custom firmware. Restart and select WiFi Hotspot to apply it. Password setup output is hidden until resumed.

## USB firmware manager

Disconnect the terminal, enter ROM download mode by holding BOOT while resetting, and open Workbench â†’ Firmware â†’ Open USB firmware manager. Select the board and save a full flash backup. Load the bundled build or choose matching bootloader, partition and application files. The manager checks the chip, flash size, image checksums and matching existing partition layout, then asks for confirmation and verifies the write by readback.

Recovery can restore a full 4 MB backup after confirmation. Verify the backup belongs to the same board. Keep backups private because they can contain credentials. Encrypted or secure-boot devices are rejected. Keep USB connected throughout writing. The manager deliberately rejects partition layout changes.

The bundled build metadata and SHA-256 hashes are in `app/src/main/assets/workbench-s3-4mb/manifest.json`. Firmware source is in `firmware/bit-pirate`. The native USB transport is adapted from the local ESP Flasher project and uses its esp-serial-flasher checkout.

## Build

Install JDK 17, Android SDK 37, NDK 28.2.13676358 and CMake 3.22.1. Clone with submodules or run `git submodule update --init --recursive` to obtain the pinned native flasher library.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Build the firmware from `firmware/bit-pirate` with `py -3.10 -m platformio run -e s3-supermini`. The matching artifacts are in `.pio/build/s3-supermini`.

## Recovery with a computer

If the board does not boot, hold BOOT while resetting to enter ROM mode. Use esptool with the correct port and the board's own full backup:

```powershell
python -m esptool --chip esp32s3 --port COM8 write-flash --flash-size 4MB 0x0 backup.bin
```


## Credits and licenses

- [ESP32 Bit Pirate](https://github.com/geo-tp/ESP32-Bit-Pirate) by geo-tp, MIT. The bundled firmware is a modified build of v1.9. Its upstream license is retained in `firmware/bit-pirate/LICENSE`.
- [ESP Flasher](https://github.com/Dzarda7/esp-flasher-android) by Jaroslav Burian, MIT. Adapted Android USB transport retains its notice in `app/src/main/cpp/LICENSE-flasher.txt`.
- [Espressif esp-serial-flasher](https://github.com/espressif/esp-serial-flasher), Apache-2.0, included as a pinned submodule.
- Roboto is distributed under the SIL Open Font License in `app/src/main/assets/licenses/Roboto-OFL.txt`.
- Other firmware dependencies retain their respective licenses.

## Community firmware

Browse the Community section in the firmware library. Submit a release or follow the build guide at [ESP32 Community Firmware](https://github.com/l3ad3r1/esp32-community-firmware). Entries appear after maintainer review.
