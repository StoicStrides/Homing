# Homing

Private, end-to-end encrypted location sharing for two paired Android phones.
No accounts, no servers, no third parties: data travels only between your two phones.

## Status

**Milestone 1: foundations** (this branch)

- Identity keys (X25519 for encryption, Ed25519 for signing), generated on the phone
- Encrypted database (SQLCipher), with its key protected by Android Keystore
- In-person pairing by QR code, with a 30-digit safety number to compare
- App lock with PIN, optional fingerprint, and a duress PIN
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

## Security notes

- The duress PIN unlocks the app normally and records a silent SOS for your partner
  (delivered once transports are in place, milestone 3).
- Fingerprint unlock is optional and cannot trigger the duress PIN.
- PINs are hashed with Argon2id. After 5 wrong attempts, waits start at 30 seconds and double each time, up to an hour.
