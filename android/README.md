# Lights for Android

Native Android companion to the Qt Lights desktop app. Minimum Android 8.0 (API 26); the APK contains no native CPU libraries and supports ARM, ARM64 and x86 devices.

## Controls

- Individual bulbs, rooms and all lights: on/off, brightness, white temperature, arbitrary RGB color, stored room profiles applied at power-on, and Govee-reported state with command verification.
- Routines: add, edit, enable, delete and run now; time, weekdays, any/reachable/unreachable ping condition; multiple room actions with independent power, brightness, temperature and color choices. Color takes precedence when both color and white temperature are selected; an off action does not write color or brightness afterward.
- Presence: configurable ping host, room/global on/off rules, two-sample confirmation for transitions.
- Audio: microphone or Android playback capture, room/global selection, adaptive loudness response, brightness-only changes, interval, per-device/global gaps, maximum commands per tick and brightness deadband. Android playback capture needs Android 10+, system consent, and an audio source app that allows capture. Desktop PulseAudio monitoring remains on the desktop.
- Infrared: Mini/RM4/Pro discovery, direct IP access, hub room names, remote creation/removal, Acer H6510BD preset, learned buttons, sending, Menu-only test, forgetting a button, cancellation, hub identity and lock checks.
- Combined diagnostics, secure API-key storage, desktop JSON import and credential-free backup export.

## Pairing and synchronization

1. Install the updated desktop Lights 0.2.0 package and start it.
2. On the desktop open **Phone sync**, choose the desktop address reachable from the phone (this workstation currently uses `192.168.1.150`), and copy the pairing code.
3. In Android open **Settings → Pair with desktop**, paste that code and save. Pairing securely copies the API key, initial preferences and infrared remotes. Both devices use the same Govee account.
4. Routines now sync both ways. Independent changes merge; conflicting edits keep both versions with a descriptive conflict-copy name. Deleting an unchanged routine propagates too.
5. Light commands notify the other app to refresh its Govee state. The phone checks sync every five seconds while open or with its background service running. Both apps also refresh bulb state about every 30 seconds and discover newly added account bulbs about every two minutes.

Pairing uses HTTPS with an explicitly pinned certificate and a private random token. The desktop listens on TCP 43829 while Lights is open. Existing WireGuard routes to `192.168.1.x` and `192.168.42.x` support the desktop and the saved Mini at `192.168.42.7`. No internet port forwarding is needed. Broadcast hub discovery only works on the local broadcast network; direct-IP operations work through a routed VPN.

Bulb onboarding is still done in Govee Home, as with the original desktop app. After a bulb joins that account, both Lights apps see it automatically or with Refresh. Govee can take time to report a physical state; the phone distinguishes queued/sending/retrying controls, accepted commands, and observed bulb state. Failed controls remain visible on the bulb and room. Slow status requests do not block controls, and requests for separate bulbs can run concurrently. Temporary connection errors, rate limits, and server errors get up to three attempts; newer choices supersede older queued values or retries. Off also cancels pending color/brightness changes. Infrared sends are not automatically retried.

Only one app executes shared schedules. Desktop is the default; **Presence & audio → Run shared schedules on** transfers ownership. If selecting the phone, start its background automation. The desktop Phone sync dialog can reclaim schedule ownership. A lost connection does not silently transfer ownership.

The desktop must be running for routine synchronization. Direct Govee and BroadLink controls still work independently. Offline routine edits are saved and reconciled on reconnect. Phone presence across WireGuard means network reachability, not physical presence at home.

## Android background operation

Use **Presence & audio → Start automation** for schedules/presence/sync while the app is closed. Android displays an ongoing notification with a Stop action. Optional resume-after-boot applies to automation; audio capture must be started interactively with Android's permission. Allow unrestricted battery use if your phone vendor stops services. The background service holds a partial wake lock while enabled, so leave schedules on the desktop when phone execution is unnecessary.

Audio capture does not record or save an audio file. Phone playback capture cannot bypass another app's capture restrictions. Microphone mode handles sound playing in the room. Saved per-room audio settings use the same limits and brightness algorithm as the desktop app.

## Build

Requires a JDK with Java 8 cross-compilation support, Python 3, Android SDK platform 36 and Build Tools 36.0.0. No Gradle download or third-party Android dependency is required.

```sh
python3 build.py --sdk /path/to/android-sdk
```

The signed APK is written to `build/Lights-1.0.2.apk`. A personal signing key is generated once under `.signing/`, mode 0700, with private files mode 0600. Keep that directory privately backed up: future updates must use the same key. It is excluded from Git and source archives. Do not commit it.

`assets/initial-*.json` are optional personal presets, also excluded from Git. The delivered APK includes the owner's existing non-secret settings/routines/IR buttons. A clean checkout works without those files and obtains settings during pairing. API keys and pairing credentials are never embedded in the APK.

Protocol tests are in `tests/BroadlinkTest.java`; they simulate a hub and compare framing, encryption, authentication, sending and learning. The instrumentation test covers native screens, Govee command payloads, TLS pairing, two-way routine edits, status events, new-bulb refresh and the foreground service using simulated devices. Physical phone permissions, VPN transport and appliance reception still require testing on the user's devices.

## Changes

### 1.0.0 — 2026-11-27

Initial native Android app preserving the desktop control categories, with two-way routine sync and cross-device state refresh. Desktop integration is version 0.2.0.

### 1.0.1 — 2026-11-27

- Preserve scroll position when applying controls, refreshing devices, and returning to a screen.
- Replace hexadecimal entry with a visual color picker, live preview, hue/saturation/brightness controls, and preset swatches. Use the same picker for light controls and routine actions.
- Keep the same signing key so this APK updates the existing app and retains pairing, routines, and settings.

### 1.0.2 — 2026-11-29

- Separate bulb controls from device/status polling so a slow refresh cannot hold up Off or color changes. Send independently to multiple bulbs while preserving per-bulb order and pacing account/device requests.
- Coalesce superseded commands, cancel older retries and profile actions when appropriate, and preserve independent brightness/color actions in overlapping routines. Restore the selected white/RGB profile mode on power-on.
- Retry temporary transport/server failures and rate limits up to three attempts with backoff and Retry-After support. Keep authentication and permanent failures visible instead of silently dropping a tap.
- Show queued, sending, retrying, accepted/unconfirmed and failed state on bulb controls, with room pending/failure counts. Keep old status responses from confirming newer commands, and recover when the polling queue is full.
- Retain infrared, two-way desktop sync, routines, presence/audio, the visual color picker, scroll retention, package ID and signing key. Desktop 0.2.0 remains compatible.
