# KL Ticket Scanner

Live camera scanner for Kerala State Lottery tickets. No photo upload: point the camera at a ticket and it reads the number on the phone, then checks it against the draw result you loaded.

## How it reads a ticket

- **Printed ticket number** (e.g. `PB 123456`): read live with on-device text recognition. The same number has to appear in two frames before it is accepted, to avoid misreads.
- **Linear barcode**: read live; if it carries the series and number, it is used straight away. Whatever a barcode holds is shown on screen.
- **QR code**: detected but not decoded. The lottery department encrypts it, and only the official Bhagya Keralam app can read it.

## How it checks a prize

1. Tap **Load draw result**. The official results page (statelottery.kerala.gov.in) opens inside the app. Tap the PDF of the draw you bought; the app reads it and goes back to the scanner.
   If that page will not load, download the PDF in your browser and use **Open result PDF**.
2. Scan tickets one after another. Each shows WINNER with the prize tier, or "No prize in this draw".

Rules used: 1st to 3rd prize need series and number; consolation is the same six digits in another series; 4th prize onward match the last four digits.

## Build the APK

**GitHub (no software needed):** push this folder to a GitHub repo. The workflow in `.github/workflows/build-apk.yml` runs automatically. Open the Actions tab, open the latest run, and download `KLTicketScanner-apk` (a zip containing `app-debug.apk`).

**Android Studio:** File > Open this folder, wait for Gradle sync, then Build > Build APK(s).

**Command line** (Android SDK installed, `ANDROID_HOME` set): `./gradlew assembleDebug`. Output: `app/build/outputs/apk/debug/app-debug.apk`.

Install on the phone by opening the APK and allowing "install unknown apps" for your file manager or browser.

Not an official app. Always confirm a win against the official result before claiming.
