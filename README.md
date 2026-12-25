# VoltWise

**A free, ad-free alternative to AccuBattery for Android.**

VoltWise measures how much your battery has really worn out, shows live charging and
discharging stats, and warns you when to unplug, so your battery lasts longer.
No ads, no account, no internet permission: everything stays on your phone.

> VoltWise is an independent app. It is not affiliated with or endorsed by AccuBattery or its developers.

---

## Download

**Release 1 (v1.0):** [`release/VoltWise-v1.0.apk`](release/VoltWise-v1.0.apk)

| | |
|---|---|
| Version | 1.0 (build 1) |
| Size | 1.1 MB |
| Android | 8.0 or newer (API 26+) |
| SHA-256 | `2428F36CC3DFF0E38E00BCCD39985E1018D6E8473E25099C5474A2E9E7A7E0DD` |

### Install

1. Copy `VoltWise-v1.0.apk` to your phone, or send it to yourself.
2. Open it. If Android asks, allow **Install unknown apps** for the app you opened it with
   (Files, Chrome, WhatsApp, …).
3. Tap **Install**, then open VoltWise and allow notifications. Notifications are used for the
   charge alarm and the live status.

Samsung, Xiaomi and some other phones close background apps aggressively. For accurate
tracking, set VoltWise's battery usage to **Unrestricted**: *Settings → Apps → VoltWise → Battery*.

---

## Features

### Now
- Live charge or discharge current (mA), power (W), temperature and voltage
- Charge in mAh for the current session and the wear it is costing
- Time to your alarm level and to 100%
- **Wear cost**: how many cycles charging to 80% or to 100% costs
- **Battery lasts for**: time left with the screen on, screen off, or a typical mix
- Screen-on and screen-off drain per hour
- Graph of recent current

### Health
- **Battery health %**: estimated capacity compared with design capacity
- Measured from your own charges: the charge flowing in, divided by the percent gained.
  Uses a weighted average of your last 5 charges of 30% or more.
- **Battery wear** in cycles, with cycles per day over the past 7 and 30 days
- Capacity per charge over time

### History
- Every charge: start → end %, duration, mAh, implied capacity, average current, wear, peak temperature
- Every discharge: screen-on and screen-off time, percent used, drain rates

### Alarms
- **Charge alarm** at a level you choose (default 80%)
- **Heat alarm** above a temperature you choose (default 45 °C)

### Import from AccuBattery
Switching from AccuBattery? Copy its numbers from AccuBattery's Health tab into
*Settings → Import from AccuBattery*: estimated capacity, percent charged, wear cycles
and days tracked. VoltWise starts from them and replaces them with its own measurements
as you charge. AccuBattery has no export feature, so this is manual.

---

## How accurate is it?

VoltWise measures health from real charge sessions, the same method AccuBattery uses.
For the best results:

- Charge **30% or more** in one go. Longer charges from a low level (below 20%) are more accurate.
- Use a **wall charger**. A PC's USB port often supplies less power than the phone uses,
  and those sessions don't count toward health.
- Give it **about 5 charges** before trusting the number.

Before that, VoltWise shows a rough estimate from the phone's charge counter. Some phones
(e.g. Samsung) report this counter on the high side, so a measured value replaces it.

### What VoltWise can't read
Some phone makers keep their own health and cycle-count figures (Samsung's "ASOC", for example)
where normal apps can't read them. VoltWise can only show those on Android 14+, through
the public cycle-count API, or where the phone allows it.

---

## Privacy

- No internet permission. VoltWise cannot send data anywhere.
- No ads, analytics or accounts.
- History is stored only in the app's private storage on your phone.
  Uninstalling the app deletes it.

Permissions used: notifications, foreground service (to keep measuring in the background),
start at boot (to resume measuring after a restart), vibrate (alarms).

---

## Build it yourself

Requirements: Android Studio (or JDK 17+) and the Android SDK (platform 35).

```bash
# Debug build
./gradlew assembleDebug          # Windows: gradlew.bat assembleDebug

# Signed release build (needs signing/keystore.properties; see below)
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/<debug|release>/`.

### Signing
Release builds are signed with a private key that is **not** part of this repository.
The build looks for `keystore.properties` in `signing/` inside the project, or in a
`VoltWise-signing-key-PRIVATE/` folder next to the project. That file points to the key
and holds its password.

- **Keep the key private and backed up.** Never publish it.
- Every future update must be signed with the **same key**, or Android refuses to install it
  over the old version. If the key is lost, users have to uninstall (and lose their history)
  before installing a new build.
- Without `keystore.properties`, release builds are produced unsigned.
- Building from the command line needs the SDK location: set `ANDROID_HOME`, or create
  `local.properties` with `sdk.dir=<path to Android SDK>`. Android Studio does this for you.

### Project layout
```
app/src/main/java/com/voltwise/app/
  Battery.kt         reading the battery (current, charge counter, design capacity) + wear model
  MonitorService.kt  background service: sampling, charge/discharge sessions, alarms
  Store.kt           settings, session history, health and wear calculations
  MainActivity.kt    the UI (Jetpack Compose): Now, Health, History, Settings
```

### Wear model
A full 0 → 100% charge counts as one cycle. Each percent above 80% counts extra,
rising to 2× at 100%, because high charge levels stress lithium-ion cells the most.

---

## Changelog

### v1.0 (Release 1), 25 Dec 2026
- First release
- Live current, power, temperature and voltage
- Health from measured charge sessions (average of last 5)
- Wear tracking, wear cost, cycles per day
- Battery-life estimates (screen on, screen off, mixed)
- Charge and heat alarms
- Charge and discharge history
- Import of results from AccuBattery
