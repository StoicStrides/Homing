# Homing

Private, end-to-end encrypted location sharing for two paired Android phones.
No accounts, no servers, no third parties: data travels only between your two phones.

## Status

**Milestone 1: foundations** (this branch)

- Identity keys (X25519 for encryption, Ed25519 for signing), generated on the phone
- Encrypted database (SQLCipher), with its key protected by Android Keystore
- In-person pairing by QR code, with a 30-digit safety number to compare
- App lock with a 4–10 digit PIN, optional fingerprint or face unlock, and an optional duress PIN
- Screenshots and screen recording blocked; nothing included in backups

Coming next: location and offline map (2), transports over Bluetooth, direct, Tor and SMS (3),
safety features (4), places and timeline (5), Walk me home, lost phone and widget (6).

## Building

Requires JDK 17+ and the Android SDK (platform 35).

```
./gradlew testDebugUnitTest   # run the unit tests
./gradlew assembleDebug       # build app/build/outputs/apk/debug/app-debug.apk
```

Every push and pull request is also built and tested by GitHub Actions, which keeps
the debug APK as a downloadable artifact for 14 days.

## Installing on your phones

1. Download `app-debug.apk` from the latest successful GitHub Actions run (or build it yourself).
2. Copy it to each phone and open it. Android will ask you to allow installs from that app (Files, Chrome or similar).
3. Open Homing, set up your name, number, PIN and duress PIN.
4. With both phones together, scan each other's codes and check the safety numbers match.

Release builds will be signed with a key kept offline, so updates can only come from you.

## Privacy

Homing never sends your data to any third party: no company, no server, no analytics, no ads,
no crash reporting service, and not the AI tools used to help write the code (including Claude).
The app has no connection to Anthropic or anyone else.

- **No internet access in this version.** The app doesn't request Android's internet permission, so it
  cannot use the network at all. Every build checks this (`./gradlew verifyNoNetworkAccess`) and fails if
  any code or library adds it.
- **From milestone 3**, network use will be limited to end-to-end encrypted messages to your partner's
  phone (Bluetooth, direct connection, Tor) and encrypted SMS. The build check will be tightened to match.
- **Crash details** are kept only on the phone. If the app closes unexpectedly, it offers to let you copy
  the error next time it opens. They contain no locations, names, keys or PINs.
- **No Google Play Services**, Firebase or similar SDKs are used.

## Security notes

- The duress PIN unlocks the app normally and records a silent SOS for your partner
  (delivered once transports are in place, milestone 3).
- The duress PIN is optional, and can be set up, changed or turned off in Settings (your main PIN is required).
- Fingerprint or face unlock is optional and cannot trigger the duress PIN.
- PINs are hashed with Argon2id. After 5 wrong attempts, waits start at 30 seconds and double each time, up to an hour.
