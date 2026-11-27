# LED Studio (prototype 0.1.0)

Android native Kotlin prototype for a 10×30 LED curtain.

## Implemented
- BLE scan for controller names containing `ISP` / `D0BA07`.
- BLE connection and GATT service discovery for the known characteristics.
- 10×30 touch canvas, color palette, clear/fill, and local save.

## Safety and compatibility
This prototype deliberately does not transmit BLE commands yet. The exact ISP-D0BA07 command framing, encryption, and firmware compatibility have not been verified. UUID discovery alone does not prove that a controller accepts a particular protocol. The write path must be validated before enabling LED control.

## Build
Open the project in Android Studio with JDK 17+ and Android SDK 35, sync Gradle, then run `:app:assembleDebug`.

A GitHub Actions workflow is included to build a debug APK on pushes to `main` or `master`.
