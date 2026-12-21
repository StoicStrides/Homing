# Homing

Private, end-to-end encrypted location sharing for two paired Android phones.
No accounts, no servers, no third parties: data travels only between your two phones.

## Status

**Milestone 1: foundations** (done)
- Identity keys (X25519 for encryption, Ed25519 for signing), generated on the phone
- Encrypted database (SQLCipher), with its key protected by Android Keystore
- In-person pairing by QR code, with a 30-digit safety number to compare
- App lock with a 4–10 digit PIN, optional fingerprint or face unlock, and an optional duress PIN

**Milestone 2: location and map**
- Background location from the phone's own GPS only (never Google's location service)
- Adaptive updates: every 90 s when moving, every 15 min when still or below 15% battery;
  the motion sensor wakes it early when you start moving
- Pause and resume from the app or the notification; restarts after a phone restart
- 30-day location history in the encrypted database, older points deleted automatically
- Fully offline UK map (MapLibre + a PMTiles file you copy onto the phone), dark and pink,
  with your position as a gliding, pulsing dot

**Milestone 3, part 1: the phones talk to each other**
- End-to-end encryption with the Noise KK protocol (X25519, ChaCha20-Poly1305, SHA-256),
  checked byte-for-byte against an independent implementation
- Tor runs inside Homing; each phone has a private onion service only its partner knows
- Locations queue in an outbox and are delivered, and confirmed, whenever the phones can connect,
  so nothing recorded while out of signal is lost
- Partner's position and status on the map, pause notices, and a loud alert if they use the duress PIN

**Milestone 4: safety**
- SOS: hold the red button (map, or the quick-settings tile, which works from the lock screen) for
  2 seconds. Location then goes to your partner every 10 seconds, even if sharing is paused, and the
  SOS screen shows when their phone received it. Ending it needs your PIN.
- Duress PIN: starts a silent SOS that nothing on your phone shows. Entering the duress PIN to "end"
  a visible SOS makes it look ended while it carries on silently and tells your partner.
- Emergency texts: when the internet isn't getting through, SOS, duress and low-battery alerts go by
  text (one at the start, then every 2 minutes during an SOS). Each text is end-to-end encrypted with
  its own key from a one-way ratchet, and old or repeated texts are refused. Hidden texts go straight to
  Homing and don't appear in messages apps; plain texts are a fallback. Settings has a test button.
- Last-gasp: your last position goes to your partner at 5% battery and when the phone switches off.
- Lost-contact alert: tells you when nothing has arrived from your partner's phone for 30 minutes
  (adjustable or off; 5 minutes during their SOS). Their SOS alert sounds like an alarm until opened.

**Milestone 5: places and timeline**
- Long-press the map to mark a place (name and size); places sync to both phones, newest edit wins,
  and deletions sync too. Each of you chooses which arrivals and departures notify you.
- Arrivals and departures are worked out on the moving phone from its own GPS, with a margin so a
  jittery fix at the edge doesn't flip back and forth, and sent to the partner as encrypted events.
- Status shows where each of you is ("Liv · at Home · 2 min ago"); place circles fill gently when
  someone's there.
- Timeline: each day's visits (staying within about 75 m for 5 minutes or more) and journeys, for
  either of you, over the last 30 days. Tap a visit to see it on the map, or mark an unmarked spot.

**Polish: combined places, a quieter map, pictures and items**
- A place can be up to 8 circles, drawn as one merged outline, so odd shapes are one place. Long-press
  the map while editing to add a circle; "Combine with another place" merges two, asking which name
  and alerts to keep.
- The map shows only the SOS button, one line about your partner and a menu; the controls fade while
  you move the map. Tap either of you for a card with place, battery, connection and what you have.
- Pictures for both of you and for items: cut to a small circle, stripped of all metadata, and sent
  only to your partner's phone, encrypted.
- Items (keys, wallet…): both of you see who has what. Mark one as left and Homing asks "Got it?"
  with answer buttons when you leave that place. Left items appear on the map once zoomed in.

**Milestone 6: Walk me home, lost phone, widget** (this branch)
- Walk me home: pick a destination and go. Your partner sees you every 20 seconds and your route as a
  line; it ends itself when you arrive. Stop for 5 minutes and Homing asks "Are you OK?"; no answer in
  2 minutes sends an SOS. Ending it early needs your PIN (the duress PIN starts a silent SOS).
- Lost or stolen phone (Settings → partner): stops sending to it at once, ignores anything from it,
  and can erase Homing on it. The erase request is signed with your key and names that phone, goes by
  internet and by text, and the phone confirms if it can.
- Home-screen widget: "Liv · At Home · 64% · 2 min ago", refreshed by Homing itself.

Not built: direct connection and Bluetooth (3, part 2). See the pull request for why.

## The offline map

The map is one file built from OpenStreetMap. Homing reads it from the phone and never downloads
anything. To make it on a Windows PC:

1. Download the `pmtiles` tool from https://github.com/protomaps/go-pmtiles/releases (the file with
   "Windows" in its name) and unzip it.
2. Pick a recent date from https://maps.protomaps.com/builds and run, in the unzipped folder:
   ```
   .\pmtiles.exe extract https://build.protomaps.com/YYYYMMDD.pmtiles map.pmtiles --bbox=-8.65,49.86,1.77,60.86
   ```
3. Copy `map.pmtiles` to each phone (a USB cable is the most private way), open Homing and choose
   "Choose map file".

The map style is generated by `tools/make_style.py`, and the label fonts by `tools/make_glyphs.py`
from the Inter typeface (SIL Open Font License). Map data © OpenStreetMap contributors.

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

- **Only your partner's phone.** Everything Homing sends goes to your partner's phone, end-to-end
  encrypted, through the Tor network. Neither phone learns the other's IP address, and Tor relays see
  only encrypted traffic they can't link to either of you.
- **Emergency texts** go only to your partner's number, and only for safety events. Your mobile networks
  carry them but can't read them; they see that a short text passed between your two numbers, and when.
  Homing ignores every other text it's shown and never stores them.
- **Checked on every build.** `./gradlew verifyPrivacy` fails if the app includes any library outside
  a reviewed allowlist (so no analytics, ads, Google Play Services or Firebase), and `PrivacyTest` fails
  if any code outside the transport package uses the network.
- **The map never goes online.** Its web client is replaced with one that refuses every request, and
  the map style contains no web addresses (also tested).
- **Crash details** are kept only on the phone, and offered to copy if the app ever closes unexpectedly.

## Security notes

- The duress PIN unlocks the app normally and starts a silent SOS for your partner.
- The duress PIN is optional, and can be set up, changed or turned off in Settings (your main PIN is required).
- Fingerprint or face unlock is optional and cannot trigger the duress PIN.
- PINs are hashed with Argon2id. After 5 wrong attempts, waits start at 30 seconds and double each time, up to an hour.
