# Workbench design

## Goals

Make a single Android workspace for the ESP32-S3 Super Mini with 4 MB flash. Preserve USB recovery and the existing Bit Pirate CLI.

## Architecture

- The Android activity owns a single active terminal transport. USB serial, the upstream WebSocket and the custom BLE GATT service feed the same readable log.
- BLE is enabled explicitly from USB serial. A random passkey is displayed on USB, and the board requires authenticated encrypted links. USB remains available while BLE is active.
- The device passport uses a compact, read-only `companion info` response. Optional polling runs only at recognized main prompts.
- Board profiles, pinned commands and cached examples are stored locally. Profile exports and QR codes omit passwords.
- The USB firmware manager uses the existing ESP serial flasher native library. It verifies image checksums, board identity, flash size, the existing partition layout and a full backup before writes. It reads back each write.
- Recovery restores a user-selected full backup after explicit board confirmation. Raw backups may contain credentials.

## Validation

Build and unit-test the Android app, build the S3 firmware, verify the PC flash operation, then check BLE discovery, pairing, terminal responses and device information on the S24U. Exercise the Android firmware manager with the bundled images without writing to a connected board.

## Limits

Transport switching is user initiated. Wi-Fi retries are optional. USB flashing and restoration require the board in ROM mode and physical USB access. Firmware with a different partition layout or security configuration is rejected. Wi-Fi WebSocket traffic is unencrypted. Hardware flashing through the Android manager requires a separate USB-host test.
