# REDLINE Android app — handoff

This file maps the Android app for a new reader. Every statement comes from the code at `master` commit `2481680`. Nothing here ran on a device, a bike or an emulator. Where the code says a value is a guess, this file says "hypothesis".

Protocol facts live in `NOTES.md`, `DISCOVERIES.md` and `docs/oem-behavior.md`. This file does not copy them.

## What the app is

REDLINE (package `dev.mrwick.redline`, `android/app/build.gradle.kts`) is a Kotlin and Compose app. It replaces the official Suzuki Connect app for a 2023 Gixxer SF 150. It holds one BLE link to the dash. It sends status, alert and idle-screen frames. It reads telemetry frames and stores rides.

The bottom bar has five tabs: Home, Dashboard, Stats, Trips, Settings (`MainActivity.kt`, `Tab` objects). Other screens are routes in the same `NavHost`: trip detail, routes, wrapped, mileage, service history, inspector, diagnostics, pairing, allowlist, composer, about and the settings sub-screens.

## Modules

`android/settings.gradle.kts` includes three modules.

| Module      | Path               | Content                                                                                                                            |
| ----------- | ------------------ | ---------------------------------------------------------------------------------------------------------------------------------- |
| `:app`      | `android/app`      | The app. Source root `app/src/main/kotlin/dev/mrwick/redline` (written `R/` below).                                                |
| `:protocol` | `android/protocol` | Frame encoders and decoders. `FrameType` (a531 to a537), `FrameCodec`, one class per frame type, `BikeModel`.                      |
| `:dashsim`  | `android/dashsim`  | A separate debug app, `dev.mrwick.dashsim`. It has `DashServer`, `DashService` and `RideScript`. It is out of scope for this file. |

Frame type bytes are in `protocol/src/main/kotlin/dev/mrwick/redline/protocol/Frame.kt`: `NAV` 0x31, `CALL` 0x32, `HEARTBEAT` 0x33, `MISSED_CALL` 0x34, `SMS` 0x35, `IDENTITY` 0x36, `TELEMETRY` 0x37. A frame is 30 bytes: header 0xA5, type, body, checksum, terminator 0x7F.

### Packages in `R/`

| Path                                                                                              | Role                                                                                                                                                                   |
| ------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ble/BikeBridgeService.kt`                                                                        | Foreground service. Composition root. It builds the units below and starts them in a fixed order.                                                                      |
| `ble/bridge/`                                                                                     | The units the service starts: `LinkLifecycle`, `FramePumps`, `TelemetryPipeline`, `IdleScreenProducer`, `CrashSosCoordinator`, `ServiceNotifications`, `RestartAlarm`. |
| `ble/link/`                                                                                       | Pure link rules, no Android types: `WriteQueue`, `ReconnectPolicy`, `SilenceWatchdog`, `GattSlot`.                                                                     |
| `ble/BleClient.kt`                                                                                | `BluetoothGatt` wrapper. Runs the handshake, writes, reads Device Information.                                                                                         |
| `ble/PresenceHub.kt`, `PresenceStateMachine.kt`, `BikePresenceService.kt`, `CompanionPresence.kt` | Wake on ignition through `CompanionDeviceManager`.                                                                                                                     |
| `ble/SuzukiGatt.kt`                                                                               | Service `0xFFF0`, write `0xFFF1`, notify `0xFFF2`, and the Device Information Service UUIDs.                                                                           |
| `nav/`                                                                                            | Idle-screen frames (`IdleClockGenerator`, `WelcomeFrame`, `ClusterRangeFormatter`), `NavMux`, and the parked Maps code.                                                |
| `notifications/`                                                                                  | `NotificationCaptureService`, `NotificationDispatcher`, `AlertClassifier`, `AlertTracker`, `NowPlayingProvider`.                                                       |
| `dashtext/DashText.kt`                                                                            | Fits text into dash fields as ASCII.                                                                                                                                   |
| `telemetry/`                                                                                      | `TelemetryRepository`, `RideLogger`, `DemoTelemetrySource`, `PhoneState`.                                                                                              |
| `rides/`                                                                                          | `TripRules` and `DropJudge`. Pure ride rules.                                                                                                                          |
| `location/`                                                                                       | `RideLocationTracker`, `TrackFilter`, `Rdp`, `LastParkedTracker`, `ParkSnapshotPolicy`.                                                                                |
| `thermal/`                                                                                        | Engine temperature alerts and history.                                                                                                                                 |
| `analytics/`                                                                                      | Totals, range model, fuel estimate, mileage, service ETA, wrapped, route clustering.                                                                                   |
| `data/`                                                                                           | Room database, DataStore settings, entities.                                                                                                                           |
| `safety/`                                                                                         | `CrashDetector`, `SosController`, `SosAlarmReceiver`, SOS screens.                                                                                                     |
| `weather/`                                                                                        | Open-Meteo client and cache.                                                                                                                                           |
| `export/`                                                                                         | GPX, CSV, share text and share card.                                                                                                                                   |
| `ui/`                                                                                             | Compose screens, one folder per feature. `ui/lock/` holds the app lock.                                                                                                |

## Build and test

Run all commands from `android/`.

```bash
export ANDROID_HOME=/home/mrwick/Android
./gradlew --no-daemon --max-workers=2 :app:compileDebugKotlin
./gradlew --no-daemon --max-workers=2 :app:testDebugUnitTest --tests 'dev.mrwick.redline.<pkg>.<Class>'
```

- `local.properties` does not exist in worktrees. Do not create it. Set `ANDROID_HOME` instead.
- Run only the test classes your change touches. Do not run the whole suite.
- Do not run `connectedAndroidTest` or `assembleRelease`.
- Several builds can run on one machine. Keep `--max-workers=2` and `--no-daemon`. Do not run `./gradlew --stop`: it kills other builds.
- Results are in `app/build/test-results/testDebugUnitTest/*.xml`.
- `gradle.properties` pins JDK 17 (`org.gradle.java.home`). Check that path exists on your machine.
- `gradle.properties` sets `ksp.useKSP2=false`. Room needs KSP1 here. On a stale incremental cache, add `--rerun-tasks` once.
- Unit tests are JVM only. They live in `app/src/test/kotlin/dev/mrwick/redline/` (`ble`, `rides`, `notifications`, `analytics`, `data`, `thermal` and more). `:protocol` has its own tests.
- `app/src/androidTest/` holds three Room store tests (`RideStoreTest`, `RideMergeStoreTest`, `ServiceLogStoreTest`). They need a device.

The debug build has the id suffix `.debug` (`app/build.gradle.kts`), so the debug package is `dev.mrwick.redline.debug`.

`android/MORNING_QUICKSTART.sh` and `SMOKE_TEST.md` (repo root) are from the first build. This rewrite did not check them against the code.

## Service and BLE link flow

### Start

1. The user taps start in `MainActivity`, or `BootCompletedReceiver` starts the service after boot when the user enabled it. `PresenceHub` can also start it (see Presence wake).
2. `BikeBridgeService.onCreate` goes foreground first (`ServiceNotifications.startForeground`). If the BLE permission is missing, it stops itself.
3. It builds `BleClient`, `WriteQueue`, `PhoneState`, `WeatherCache`, `HeartbeatLoop`, `IdleScreenProducer`, `NavMux`, `RideLogger`, `TelemetryPipeline`, `CrashSosCoordinator`, `TempAlertMonitor`, `LinkLifecycle` and `FramePumps`. Then it attaches `PresenceHub`.
4. `onStartCommand` returns `START_STICKY`. `onTaskRemoved` schedules an exact alarm that restarts the service.
5. `onDestroy` ends the open ride with a 4 s timeout, restores DND, shuts down `BleClient` and resets `AppGraph` and `TelemetryRepository`.

### Connection states

`ConnectionState` (`R/ble/ConnectionState.kt`): `Idle`, `Connecting`, `Discovering`, `Ready`, `Disconnected(status)`, `Failed(reason)`.

### Handshake (`BleClient.runHandshake`)

1. `requestMtu(65)`.
2. A short quiet gap (the code comment says about 500 ms).
3. Enable notify on `0xFFF2` and write the CCC descriptor.
4. Wait for `onDescriptorWrite`. Only then mark `Ready`.
5. `LinkLifecycle` sends the a536 identity frame as an ALERT. The bike does not stream until it receives it (code comment, from `DISCOVERIES.md`).
6. Read Device Information (0x180A) in the background.

### Reconnect (`ble/link/ReconnectPolicy.kt`)

The policy picks the next attempt by time since the link was last Ready. Every value is "hypothesis" or "from the W3-1 task" in the code. See the timing table.

| Tier | Window       | Attempt                                               |
| ---- | ------------ | ----------------------------------------------------- |
| 1    | first 5 min  | `DIRECT` retries after 2, 5, then 10 s (10 s repeats) |
| 2    | 5 min to 1 h | cycle `DIRECT`, `AUTO_CONNECT`, `SCAN`, 30 s apart    |
| 3    | after 1 h    | `DEEP_SLEEP`: `autoConnect=true`, no scan, no timeout |

`LinkEvent.Ready` resets the policy. `GattSlot` closes the old GATT before each new `connectGatt`.

### Silence watchdog

`SilenceWatchdog` treats a Ready link with no a537 frame for 20 s as dead. `BleClient.markReady` then calls `reconnect`.

### Write path

- Producers: a 1 Hz heartbeat (`HeartbeatLoop`, only while Ready), the nav producer (`NavMux`), and one-shot alerts.
- `WriteQueue` order: ALERT, then STATUS, then NAV. A new STATUS or NAV frame replaces a queued one. ALERT frames keep their order and the cap is 32.
- One write is in flight at a time. The outer timeout is 4.5 s. Two timed-out writes in a row (9 s) raise `stuck`, and `FramePumps` then calls `bleClient.reconnect`.
- `BleClient.write` retries on `WRITE_REQUEST_BUSY` (status 201).
- The drain drops a frame if the link is not Ready after 3 s.
- Every TX and RX frame also goes to `FrameStream` for the Inspector.

### Receive path

`TelemetryPipeline.startRx` collects notify bytes, emits them to `FrameStream`, decodes them, and updates `TelemetryRepository` for a537 frames. The first real a537 turns Demo mode off.

### Presence wake

`PresenceStateMachine` has two modes. It starts in Fallback, where the plain reconnect policy runs. The first "appeared" signal from the OS moves it to Presence mode. Then "appeared" starts the service and connects at once, and "disappeared" idles the link. If no signal arrives within 2 min after a link loss, it falls back. `CompanionPresence` has the comment "Nothing here ran on a device." It needs API 31 or higher for presence. The manifest declares `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`.

### Idle screen

`IdleScreenProducer` rotates a531 idle frames. Each slot lasts 5 s: clock and weather, then now-playing (optional), then range (optional). `NavMux` takes the Maps frame when present and the idle frame otherwise. In the service the Maps input is `flowOf(null)`, so the idle frame always wins (`BikeBridgeService.kt`).

## Frames sent and received

Wire layouts are in `NOTES.md` and `docs/oem-behavior.md`. This table only says where the app uses each type.

| Type             | Direction     | Where it is used                                                                                                |
| ---------------- | ------------- | --------------------------------------------------------------------------------------------------------------- |
| a531 nav         | phone to bike | `IdleClockGenerator` (clock, weather, now-playing, range), `WelcomeFrame` on a fresh Ready. Maps nav is parked. |
| a532 call        | phone to bike | `AlertTracker`: ring frame, repeated while ringing                                                              |
| a533 status      | phone to bike | `HeartbeatLoop`, 1 Hz while Ready                                                                               |
| a534 missed call | phone to bike | `AlertTracker`                                                                                                  |
| a535 message     | phone to bike | `AlertTracker` (SMS and allowlisted apps), `TempAlertMonitor` (engine temperature text)                         |
| a536 identity    | phone to bike | `LinkLifecycle`, on each Ready                                                                                  |
| a537 telemetry   | bike to phone | `TelemetryRepository`, `RideLogger`, `RangeTracker`, `TempAlertMonitor`                                         |

Notes:

- The a537 engine temperature is byte 25 (`TelemetryFrame.engineTempC`). Its unit is unverified. The code says "Hypothesis: °C".
- The app does not decode any other frame from the bike. An undecodable notify is logged with its type and size (`TelemetryPipeline`).
- Text for alerts goes through `DashText.fit`. The code says the dash shows ASCII only and that this is not measured.

## Data layer

### Room (`R/data/GixxerDatabase.kt`)

- Database file `gixxer.db`. Version 7. `exportSchema = false`.
- Tables: `rides`, `ride_samples`, `ride_locations`, `ride_stops`, `fuel_fills`, `service_logs`.
- `ride_stops.kind` is `KEY_OFF` or `IDLE` (`StopKind` in `RideStore.kt`).
- Explicit migrations: 4 to 5 (merge columns on `rides`), 5 to 6 (`rawByte25`, `engineTempC` on `ride_samples`, with a back-fill), 6 to 7 (create `ride_stops`).
- The builder adds `fallbackToDestructiveMigration()`. Any version step without a migration deletes all Room data: rides, samples, tracks, stops, fuel fills and service logs. There are no migrations below 4 to 5. The class comment says this is acceptable before 1.0 and "Revisit before any external release". Treat this as an open risk.
- `RideMeta.kt` keeps ride metadata in DataStore so that it survives the destructive fallback (see its class comment).

### DataStore

Files under `datastore/` in the app data dir:

| Name                 | Holder                                    |
| -------------------- | ----------------------------------------- |
| `gixxer_settings`    | `Settings.kt` (keys in its `Keys` object) |
| `gixxer_greetings`   | `Greetings.kt`                            |
| `last_parked`        | `LastParkedTracker`                       |
| `quick_destinations` | `QuickDestinations.kt`                    |
| `ride_meta`          | `RideMeta.kt`                             |
| `journey_dismiss`    | `JourneyDismissStore.kt`                  |

The maneuver hash table is a file in `filesDir` (`ManeuverMap.kt`). Maps nav is parked, so it is unused.

## Features and status

"Wired" means the code path is connected. It does not mean it ran on a bike.

| Feature                                                       | Status                                                                                   | Where                                                                 |
| ------------------------------------------------------------- | ---------------------------------------------------------------------------------------- | --------------------------------------------------------------------- |
| BLE link, handshake, reconnect, watchdog                      | wired. Rules unit-tested. Timings are hypothesis.                                        | `ble/BleClient.kt`, `ble/link/`                                       |
| Presence wake                                                 | wired. Not run on a device (code comment).                                               | `ble/Presence*.kt`, `CompanionPresence.kt`                            |
| Heartbeat a533                                                | wired                                                                                    | `ble/HeartbeatLoop.kt`                                                |
| Idle screen: clock, weather, now-playing, range               | wired. Range text rendering on the dash is unverified (`ClusterRangeFormatter` comment). | `ble/bridge/IdleScreenProducer.kt`, `nav/`                            |
| Call, missed-call and message alerts                          | wired. Every timing rule is hypothesis.                                                  | `notifications/`                                                      |
| Engine temperature alerts, gauge, 30 min chart                | wired. Unit and thresholds are hypothesis.                                               | `thermal/`, `ui/dashboard/DashboardScreen.kt`                         |
| Trip engine: start, continue, stops, end                      | wired. Every number is hypothesis.                                                       | `rides/TripRules.kt`, `rides/DropJudge.kt`, `telemetry/RideLogger.kt` |
| GPS track filter and thinning                                 | wired. Thresholds are design choices.                                                    | `location/TrackFilter.kt`, `location/Rdp.kt`                          |
| Fuel range (bars and fuel log)                                | wired. Constants are hypothesis.                                                         | `analytics/RangeModel.kt`, `RangeTracker.kt`, `FuelTankEstimator.kt`  |
| Fuel-fill log, mileage, service log and ETA, cost             | wired                                                                                    | `data/FuelFill.kt`, `data/ServiceLog.kt`, `analytics/`                |
| Stats, trips, trip merge, routes, wrapped, GPX and CSV export | wired                                                                                    | `analytics/`, `ui/`, `export/`                                        |
| Crash detection and SOS SMS                                   | wired. Opt-in. Thresholds unverified.                                                    | `safety/CrashDetector.kt`, `ble/bridge/CrashSosCoordinator.kt`        |
| Auto-DND on connect                                           | wired. Opt-in.                                                                           | `system/DndController.kt`, `ble/bridge/LinkLifecycle.kt`              |
| Last parked location                                          | wired                                                                                    | `location/LastParkedTracker.kt`                                       |
| App lock (biometric)                                          | present in `ui/lock/`. Not reviewed for this file.                                       | `ui/lock/`                                                            |
| Demo telemetry                                                | wired. A real a537 turns it off.                                                         | `telemetry/DemoTelemetrySource.kt`                                    |
| Google Maps navigation                                        | parked since 2026-06-04                                                                  | see below                                                             |

### Google Maps navigation: parked

The code comment says the notification-scrape to guessed-Mappls-ID pipeline produced wrong cluster arrows, so it was shelved.

- `BikeBridgeService` gives `NavMux` a constant-null Maps flow.
- `NotificationDispatcher` ignores Maps notifications. The handler is commented out.
- `MainActivity` marks the maneuver sweep dev tool as PARKED. The `maneuver-sweep` route is still registered.
- The classes `GoogleMapsParser`, `MapsNavSource`, `ManeuverMap`, `ManeuverClassifier`, `BitmapHasher` and `MapplsIdGuesser` still exist.
- `RideLogger` still reads `MapsNavSource.frame` for its "route active" input. It is always null while Maps is parked, so the long key-off window never applies.
- The code comment says a replacement would drive nav from the Mappls Navigation SDK. No such code exists in the repo.
- To revive the old path: pass `MapsNavSource.frame` into `NavMux` and re-enable the Maps branch in `NotificationDispatcher`.

### Crash detection

The old doc said "30 km/h drop". That is stale. The current `CrashDetector` uses the phone accelerometer, not bike speed. Defaults: impact at 35 m/s² (about 3.5 G), a speed gate of 15 km/h when a speed is known, 1.5 s settle, 8 s confirm window, stillness below 3.0 m/s², 60 s cooldown. The class comment says "STILL UNVERIFIED".

## Timing and threshold constants marked hypothesis

All values are from the code at base. None is measured on the bike unless the table says so.

| Name                                                 | Value                        | File                                             |
| ---------------------------------------------------- | ---------------------------- | ------------------------------------------------ |
| `SILENCE_TIMEOUT_MS`                                 | 20 s                         | `ble/link/SilenceWatchdog.kt`                    |
| `STUCK_AFTER_MS`                                     | 9 s (2 x `WRITE_TIMEOUT_MS`) | `ble/link/WriteQueue.kt`                         |
| `ALERT_CAP`                                          | 32                           | `ble/link/WriteQueue.kt`                         |
| `ALERT_MAX_ATTEMPTS`                                 | 3                            | `ble/link/WriteQueue.kt`                         |
| `FAST_DELAYS_MS` (10 s repeats)                      | 2 s, 5 s, 10 s               | `ble/link/ReconnectPolicy.kt`                    |
| `TIER2_DELAY_MS`                                     | 30 s                         | `ble/link/ReconnectPolicy.kt`                    |
| `DIRECT_ATTEMPT_TIMEOUT_MS`                          | 15 s                         | `ble/link/ReconnectPolicy.kt`                    |
| `AUTO_ATTEMPT_TIMEOUT_MS`                            | 60 s                         | `ble/link/ReconnectPolicy.kt`                    |
| `SCAN_TIMEOUT_MS`                                    | 15 s                         | `ble/link/ReconnectPolicy.kt`                    |
| `DEEP_SLEEP_RETRY_MS`                                | 5 min                        | `ble/link/ReconnectPolicy.kt`                    |
| `PRESENCE_WINDOW_MS`                                 | 2 min                        | `ble/PresenceStateMachine.kt`                    |
| `RING_REPEAT_MS`                                     | 10 s                         | `notifications/AlertTracker.kt`                  |
| `RING_MAX_MS`                                        | 60 s                         | `notifications/AlertTracker.kt`                  |
| `ANSWER_DECISION_MS`                                 | 2 s                          | `notifications/AlertTracker.kt`                  |
| `MAX_BACKLOG`                                        | 5 alerts                     | `notifications/AlertTracker.kt`                  |
| `LINK_LOSS_GRACE_MS`                                 | 90 s                         | `rides/TripRules.kt`                             |
| `KEY_OFF_WINDOW_MS`                                  | 10 min                       | `rides/TripRules.kt`                             |
| `KEY_OFF_WINDOW_ROUTE_MS`                            | 2 h                          | `rides/TripRules.kt`                             |
| `STOP_KEY_OFF_MS`                                    | 2 min                        | `rides/TripRules.kt`                             |
| `STOP_IDLE_MS`                                       | 5 min                        | `rides/TripRules.kt`                             |
| `GPS_FRESH_MS`                                       | 60 s                         | `rides/TripRules.kt`                             |
| `DRIFT_M`                                            | 150 m                        | `rides/DropJudge.kt`                             |
| `GPS_MOVING_KMH`                                     | 10 km/h                      | `rides/DropJudge.kt`                             |
| `MAX_ACCURACY_M`                                     | 30 m                         | `location/TrackFilter.kt`                        |
| `MAX_JUMP_SPEED_MPS`                                 | 250 km/h                     | `location/TrackFilter.kt`                        |
| `MAX_REJECTED_JUMPS`                                 | 5                            | `location/TrackFilter.kt`                        |
| `TOLERANCE_M` (RDP)                                  | 5 m                          | `location/Rdp.kt`                                |
| `CONFIRM_FRAMES`                                     | 3                            | `analytics/RangeModel.kt`                        |
| `MAX_SEGMENTS`                                       | 5                            | `analytics/RangeModel.kt`                        |
| `DEFAULT_KM_PER_BAR`                                 | 50 km                        | `analytics/RangeModel.kt`                        |
| `MAX_FRAME_GAP_MS`                                   | 60 s                         | `analytics/RangeModel.kt`                        |
| `MIN_SEGMENT_KM` / `MAX_SEGMENT_KM`                  | 1 km / 150 km                | `analytics/RangeModel.kt`                        |
| one bar = 1/6 of the tank                            | 1/6                          | `analytics/RangeModel.kt` (`setFuelLog` comment) |
| `DEFAULT_WARM_C` / `DEFAULT_HOT_C` (unit unverified) | 60 / 110                     | `thermal/TempAlertRules.kt`, `data/Settings.kt`  |
| `RIDE_GAP_MS` (temperature rules)                    | 30 min                       | `thermal/TempAlertRules.kt`                      |
| Dashboard gauge full scale                           | 160                          | `ui/dashboard/DashboardScreen.kt`                |

Other values the code calls hypothesis or assumed, with no constant in the table: the dash shows ASCII only (`DashText.kt`); a dialer shows an answered call as category "call" with "ongoing" in the text (`AlertClassifier.kt`).

## Permissions

Declared in `app/src/main/AndroidManifest.xml`: `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `RECEIVE_BOOT_COMPLETED`, `SEND_SMS`, `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`. The user also grants notification access in system settings for `NotificationCaptureService`.

## Known limits and open follow-ups

- No bike, phone or emulator test ran for this rewrite. All behaviour above comes from reading code and comments.
- `fallbackToDestructiveMigration()` can erase ride history, fuel fills and service logs on a version bump without a migration. Add migrations or drop the fallback before any release.
- Every timing and threshold in the table above is unmeasured. The OEM rules for alert timing are not recorded (`AlertTracker` cites GAP-18 to GAP-29).
- Presence wake and the companion association have never run on a device.
- Engine temperature unit is unverified. The CSV and share text label it as a hypothesis.
- The cluster rendering of range text and the idle layout are unverified (`ClusterRangeFormatter` comment).
- Maps navigation is parked. There is no code for the planned Mappls SDK path.
- Crash detection thresholds need controlled tests before anyone relies on them.
- `RideLogger` takes `MapsNavSource.frame` as its route-active input. While Maps is parked this input is always false.
- `BikeBridgeService.kt` has both a `// PARKED` comment import and a live import of `MapsNavSource`. `RideLogger` uses the live one.
- `docs/engineering-notes.md` still names the old package path `dev/mrwick/gixxerbridge`. The code uses `dev/mrwick/redline`.
- Not deliberately built: iOS, Play Store distribution, multi-bike, cloud sync, Tasker or Home Assistant, voice control, anti-theft, audio TTS. This list is carried over from the old doc. It was not re-checked against the code.
