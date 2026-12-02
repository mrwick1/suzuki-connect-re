# OEM app behavior reference (dash frames)

What the official Suzuki Connect / Ride Connect app (`suzuki.com.suzuki`) sends to the dash, and when. REDLINE copies this behavior. Later code tasks implement from this file.

## 0. Sources and limits (read first)

- **No new decompile was done for this version of the file.** The APK download was blocked. `https://d.apkpure.com/b/APK/suzuki.com.suzuki?version=latest` returned HTTP 403 with a Cloudflare "Just a moment" challenge (2026-12-02). No other mirror was tried. No APK version, new hash or signing certificate is recorded here.
- Every rule below comes from our own notes, `NOTES.md` and `DISCOVERIES.md`. Those notes record a 2026-05 JADX decompile of `base.apk`, SHA-256 `c7e3466beea3d9512c5b6f79a79377389b1bbc57dfc6986e43efa727e729f5cf`, pulled 2026-05-23. Call this **APK-0523**. `versionName` and `versionCode` of APK-0523 are not recorded (`NOTES.md` says "TBD").
- This session did not read OEM code. **No rule here has the label CODE-READ.** A later session with the APK must upgrade the labels.
- Names such as `A0.D` are ProGuard names from APK-0523. They can differ in other versions.

Confidence labels:

| Label             | Meaning                                                                                                                                                                   |
| ----------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| NOTES-ONLY (code) | Our notes cite decompiled APK-0523 code. This session did not re-read it.                                                                                                 |
| NOTES-ONLY (wire) | Our notes cite a capture of the OEM app on the wire. Captures: `m0-pairing-and-first-nav-20260523-1712.pcap` (M0, 18 min), `ride-20260524-1810.pcap` (ride, 3315 frames). |
| GAP               | Our notes do not say. A GAP stays open until the code is read.                                                                                                            |

Short cites: `N:` = `NOTES.md` section. `D:` = `DISCOVERIES.md` entry date and title.

## 1. Frame basics

| Item               | Rule                                                                                                                                            | Source class.method                       | Confidence                              |
| ------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------- | --------------------------------------- |
| Length             | Every frame has 30 bytes.                                                                                                                       | `A0.D`, `MyBleService.f`                  | NOTES-ONLY (code, wire)                 |
| Header             | Byte 0 is `0xA5`.                                                                                                                               | `A0.D`                                    | NOTES-ONLY (code, wire)                 |
| Type               | Byte 1 is an ASCII digit `'1'`..`'7'`. `'1'`..`'6'` go to the bike. `'7'` comes from the bike.                                                  | per sender                                | NOTES-ONLY (code, wire)                 |
| Padding            | Unused bytes are `0xFF`.                                                                                                                        | `A0.D`                                    | NOTES-ONLY (code, wire)                 |
| Checksum           | Byte 28. Sum of bytes 1..27 (inclusive) as one byte.                                                                                            | `SuzukiApplication.a`                     | NOTES-ONLY (code); sum form also (wire) |
| Checksum, inverted | If `K.g` is true, byte 28 is `255 - (sum % 256)`. That equals the bitwise NOT of the sum byte (our arithmetic).                                 | `SuzukiApplication.a`                     | NOTES-ONLY (code)                       |
| Terminator         | Byte 29 is `0x7F`.                                                                                                                              | `A0.D`                                    | NOTES-ONLY (code, wire)                 |
| Write type         | The OEM uses ATT Write Request (with response) on `0xFFF1`. The M0 capture has 3474 Write Requests, 3473 Write Responses and no Write Commands. | FastBle write, `MyBleService.f`, `work.g` | NOTES-ONLY (wire)                       |
| Characteristics    | Service `0xFFF0`. Write `0xFFF1`. Notify `0xFFF2`.                                                                                              | `MyBleService.a`                          | NOTES-ONLY (code, wire)                 |
| MTU request        | The OEM sends Exchange MTU Request with client MTU 517. The bike answers 65. Our notes show 5 exchanges in M0.                                  | `C0855q0.b` (`.k(bleDevice, new J(0))`)   | NOTES-ONLY (wire)                       |
| Write entry points | Two write paths exist: `MyBleService.f(byte[], int)` and `work.g(byte[])`.                                                                      | —                                         | NOTES-ONLY (code)                       |
| Rx gate            | Every Rx parser checks `b[0]==0xA5`, `b[1]==0x37`, `b[29]==0x7F`. Our notes record no checksum check.                                           | six `onClusterDataRecev`                  | NOTES-ONLY (code)                       |

`K.g` rule for our bike: `K.g` is false (see section 2). The OEM then sends the plain sum. This matches every captured frame (5619 frames round-trip in `tools/validate_pcap.py`).

GAPS from this section: GAP-1 (meaning of the `int` argument in `MyBleService.f(bytes, 36)`), GAP-2 (exact MTU value in code, `J(0)`; only the wire value 517 is known).

## 2. Model detection

| Input                     | Rule                                                                                                                                                                                                                                         | Where                                          | Confidence              |
| ------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------- | ----------------------- |
| BLE name, char at index 1 | `'A'` sets `K.g = true`. Notes say this covers Access 125 and Burgman Street. `'B'` sets `K.g = false`. Notes say this covers Gixxer SF 150, Avenis and others.                                                                              | `services/d` (connect handler)                 | NOTES-ONLY (code)       |
| Our bike                  | Advertised name starts with `SBM` + digits, so index 1 is `'B'`. `K.g` is false.                                                                                                                                                             | —                                              | NOTES-ONLY (code, wire) |
| Vehicle name              | The app stores `vehicle_model` from the user's choice. Set {`e-ACCESS`, `Access-TFT Edition`, `Burgman Street-TFT Edition`} changes a531 byte 9, a533 byte 2, and a537 parsing. `A0.C` also treats `Access` as part of its Burgman-like set. | `HomeScreenActivity`, `A0.D`, `A0.C`, `C0940y` | NOTES-ONLY (code)       |
| BTID                      | A BTID that contains `SBS51` takes the Burgman-like branch in `A0.C`.                                                                                                                                                                        | `A0.C` (`d.k()`)                               | NOTES-ONLY (code)       |
| Vehicle name for `A0.C`   | The OEM reads the name with `okhttp3.internal.platform.d.I()`.                                                                                                                                                                               | `A0.C`                                         | NOTES-ONLY (code)       |
| Energy mode               | The string `Energy Consumption` in `d.G()` selects an EV decode of a537 bytes 25-27.                                                                                                                                                         | `HomeScreenActivity`                           | NOTES-ONLY (code)       |

Per-model branches that touch the wire:

| Branch                        | Effect                                                                                  | Applies to `BM11`?  |
| ----------------------------- | --------------------------------------------------------------------------------------- | ------------------- |
| `K.g` true                    | Inverted checksum. a533 bytes 16-27 are all `0xFF`. a533 byte 15 is `e.u0 ? 'Y' : 'N'`. | No (assumed, GAP-3) |
| TFT set + `n0[0]=='0'`        | a531 byte 9 becomes `0x20`.                                                             | No (assumed, GAP-3) |
| TFT set                       | a533 byte 2 becomes the raw phone battery percent.                                      | No (assumed, GAP-3) |
| Burgman-like set or `SBS51`   | Mappls IDs 58 and 74 map to different cluster bytes (section 3.4).                      | No (assumed, GAP-3) |
| Access-TFT / Burgman-TFT / EV | a537 byte 24 and bytes 25-27 decode differently (section 10).                           | No (assumed, GAP-3) |

**GAP-3.** Our notes never mention the code `BM11`. The only recorded name rule reads index 1. The stored `vehicle_name` of our bike was never read. The "not in the Burgman set" claim is a hypothesis (`vehicleModel` is `null` in our app). One Frida read of `d.I()` would settle it. **GAP-4.** How the OEM derives a model code from name characters beyond index 1 is not recorded.

## 3. Type `'1'` navigation frame (a531)

Sender: `A0.D(int maneuver, int category, String status, String status2)`. Fields come from `A0.C(Mappls AdviseInfo)`. Confidence for the byte map: NOTES-ONLY (code), checked against wire (M0 and ride).

### 3.1 Bytes

| Byte  | Content  | Rule                                                                      |
| ----- | -------- | ------------------------------------------------------------------------- |
| 0     | `0xA5`   | constant                                                                  |
| 1     | `'1'`    | constant                                                                  |
| 2     | maneuver | cluster byte (section 3.3). `0x2E` when status is degraded (section 3.2). |
| 3     | `0xFF`   | forced                                                                    |
| 4-7   | `p0`     | distance to next maneuver. 4 ASCII chars, leading zeros.                  |
| 8     | `m0`     | unit of `p0`: `'K'` if Mappls text says km, else `'M'`.                   |
| 9-14  | `n0`     | ETA. 6 ASCII chars.                                                       |
| 15-17 | `0xFF`   | forced                                                                    |
| 18-21 | `q0`     | distance to go. Same format as `p0`.                                      |
| 22    | `o0`     | unit of `q0`: `'K'` or `'M'`.                                             |
| 23    | status   | one digit (section 3.2)                                                   |
| 24    | status2  | continue flag (section 3.6)                                               |
| 25-27 | `0xFF`   | forced                                                                    |
| 28    | checksum | section 1                                                                 |
| 29    | `0x7F`   | constant                                                                  |

Template before the forced bytes: `"?110" + p0 + m0 + n0 + "000" + q0 + o0 + status + status2 + "00000"`. The code then writes the forced bytes. When the flag `A0.a0` is true, the code sets `p0` and `q0` to `"0000"` first.

### 3.2 Status digit and the byte-2 swap

| Digit | Condition                                | Meaning                   | Reset                           | Confidence                            |
| ----- | ---------------------------------------- | ------------------------- | ------------------------------- | ------------------------------------- |
| `'0'` | `C.e1` true (no signal) or airplane mode | phone offline             | clears when signal returns      | NOTES-ONLY (code, wire)               |
| `'1'` | none of the others                       | normal                    | —                               | NOTES-ONLY (code, wire)               |
| `'2'` | `A0.X`                                   | route recalculating       | one frame, then `v0` resets it  | NOTES-ONLY (code, wire)               |
| `'3'` | `A0.b0`                                  | via-point reached         | sticky until the next via point | NOTES-ONLY (code); never seen on wire |
| `'4'` | `A0.Z`                                   | GPS provider off          | clears when GPS returns         | NOTES-ONLY (code)                     |
| `'5'` | `A0.a0`                                  | destination reached       | no reset found in source        | NOTES-ONLY (code, wire)               |
| `'6'` | `A0.v0`                                  | phone has no data network | clears when network returns     | NOTES-ONLY (code, wire)               |

- Order of the checks in the `v0` chain is not recorded (GAP-5). Airplane mode sets `'0'`. GPS off then sets `'4'` (order as quoted in `N:` "a531 navigation message construction").
- **Byte-46 swap.** If status is in {`'0'`,`'2'`,`'4'`,`'6'`}: if the saved value `n1` is 0, save the real maneuver in `n1`; then send `46` (`'.'`). If status is in {`'1'`,`'3'`,`'5'`}: if `n1` is not 0, send `n1` and clear it; else send the maneuver as passed. NOTES-ONLY (code). NO-SIM capture: status `'0'` with byte 2 `0x2E`. WITH-SIM capture: status `'1'` with byte 2 `0x08`. (wire)
- Cluster text: with status `'0'` the cluster showed "Searching for network" (observed). The text for `'2'`, `'4'`, `'6'` is not observed (GAP-6).
- Observed: status `'6'` lasted one 32.5 s block with frozen distance and ETA and byte 2 `46`. Status `'2'` lasted exactly one frame at a reroute. (ride)

### 3.3 Maneuver byte path

`A0.C` translates the Mappls maneuver ID (`aVar.f`, range 0..75) into `e0`, a cluster byte (1..52). `A0.D` receives `e0` or `f0` from the caller `v0`. Notes say `f0` is a blink or alert variant (GAP-7: when `f0` is used and what it holds). The hop from `e0` to byte 2 crosses a call edge that JADX could not recover. Our notes call it a strong inference, not a traced assignment (`D:2026-05-25 Mappls maneuver ID ≠ Suzuki cluster byte`; research note 2026-06-07).

Support for the inference (our reading, not a rule): the ride capture shows byte 2 values 1, 4, 5, 8, 9, 14 and 39. Under the table below these are Mappls 0, 3, 4, 7, 8-10, 14 and 41. Raw Mappls 39 has no icon and no mapping. Cluster byte 39 exists.

Cluster glyphs are **not verified on the bike**. `docs/cluster-byte-glyphs.md` is empty.

### 3.4 Maneuver table (default branch, includes `BM11` if GAP-3 holds)

Source: `A0.C` if-chain, as ported into `ManeuverMap.mapplsIdToClusterByte` and `docs/superpowers/specs/2026-05-25-maneuver-id-rework-design.md`. Confidence: NOTES-ONLY (code). The meaning column is our reading of the phone-side icons in `docs/mappls-id-icons.md`. The OEM does not label them.

| Mappls ID  |          Cluster byte | Meaning (our reading)        |
| ---------- | --------------------: | ---------------------------- |
| 0          |                     1 | turn left                    |
| 1          |                     2 | slight left                  |
| 2          |                     3 | sharp left                   |
| 3          |                     4 | turn right                   |
| 4          |                     5 | slight right                 |
| 5          |                     6 | sharp right                  |
| 6          |                     7 | U-turn left                  |
| 7          |                     8 | straight                     |
| 8, 9, 10   |                     9 | position dot / arrival group |
| 11         |                    11 | keep left                    |
| 12         |                    12 | keep right                   |
| 13         |                    13 | T-junction left              |
| 14         |                    14 | T-junction right             |
| 15         |                    31 | fork left                    |
| 16         |                    32 | fork right                   |
| 17         |                    29 | exit left                    |
| 18         |                    30 | exit right                   |
| 19         |                    27 | merge left                   |
| 20         |                    28 | merge right                  |
| 21         |                    33 | straight with crossbar       |
| 22         |                    34 | U-turn wide left             |
| 23         |                    35 | slight-left ramp             |
| 24         |                    36 | U-turn wide right            |
| 25         |                    37 | slight-right ramp            |
| 26, 27, 28 |                    31 | fork left group              |
| 30, 31     |                    32 | fork right group             |
| 41         |                    39 | U-turn right                 |
| 50         |                    40 | depart N                     |
| 51         |                    41 | depart NE                    |
| 52         |                    42 | depart E                     |
| 53         |                    15 | depart SE                    |
| 54         |                    16 | depart S                     |
| 55         |                    17 | depart SW                    |
| 56         |                    18 | depart W                     |
| 57         |                    19 | depart NW                    |
| 58         | 46 (Burgman-like: 44) | roundabout exit variant |
| 59         |                    47 | roundabout exit variant |
| 60         |                    48 | roundabout exit variant |
| 61         |                    49 | roundabout exit variant |
| 62         |                    50 | roundabout exit variant |
| 63         |                    51 | roundabout exit variant |
| 64         |                    52 | roundabout exit variant |
| 65         |                    20 | roundabout exit variant |
| 66         |                    21 | roundabout exit variant |
| 67         |                    22 | roundabout exit variant |
| 68         |                    23 | roundabout exit variant |
| 69         |                    24 | roundabout exit variant |
| 70         |                    25 | roundabout exit variant |
| 71         |                    26 | roundabout exit variant |
| 72         |                    45 | roundabout, generic          |
| 73         |                    38 | motorway exit left           |
| 74         | 44 (Burgman-like: 38) | motorway exit                |
| 75         |                    10 | motorway exit right          |

Notes:

- Mappls IDs with no row (29, 32-40 and 42-49; the rework spec lists 36 as an explicit no-op) cause no change. The OEM leaves `e0` as it was. Our notes call this "keep the last glyph". NOTES-ONLY (code).
- Cluster bytes 43 and 53+ come from no Mappls ID in the default branch.
- Cluster byte 44 has two sources (Mappls 74 default, Mappls 58 Burgman-like).
- Rows 58-71 carry no rotation label. `docs/mappls-id-icons.md` and `docs/cluster-byte-glyphs.md` disagree on CW or CCW for IDs 62-64 and 69.

### 3.5 ETA, distance and cadence

| Item                                          | Rule                                                                                                                                                                                                      | Confidence              |
| --------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------- |
| ETA source                                    | `aVar.e`. It is an arrival clock time, not the current time.                                                                                                                                              | NOTES-ONLY (code, wire) |
| ETA, 12 h                                     | `HHMMAA`, for example `0517PM`. Hour is zero-padded.                                                                                                                                                      | NOTES-ONLY (code, wire) |
| ETA, 24 h                                     | `HHMM` padded to 6 chars with leading zeros (`001730`). Not captured. Our app builds `HHMM00`. The two forms disagree (GAP-8).                                                                            | NOTES-ONLY (code)       |
| What selects 12 h or 24 h                     | Notes say "locale". The exact call is not recorded (GAP-9).                                                                                                                                               | GAP                     |
| Distance source                               | `p0` from `aVar.c`, `q0` from `aVar.d`.                                                                                                                                                                   | NOTES-ONLY (code)       |
| Rounding                                      | `p0` is rounded to the nearest 10. Below 10 km the text has one decimal (`05.6`).                                                                                                                         | NOTES-ONLY (code, wire) |
| Unit                                          | `'K'` if the Mappls text says km, else `'M'`. No unit swap was seen on the wire.                                                                                                                          | NOTES-ONLY (code, wire) |
| Samples on the wire                           | `0080M`, `0160M`, `01.3K`, `05.6K`.                                                                                                                                                                       | NOTES-ONLY (wire)       |
| Rules for 10-99.9 km and for 100 km and above | Not recorded (GAP-10).                                                                                                                                                                                    | GAP                     |
| Rounding of `q0`                              | Notes say "same format rules as `p0`". Not checked on the wire (GAP-11).                                                                                                                                  | GAP                     |
| Send cadence                                  | Mean rate 2.7 frames/s in M0 (2988 writes) and in the ride (2715 frames). During the arrival hold, 710 frames came in 155 s (4.6/s). Hypothesis: the timer tick is 200 ms (one note mentions a 200 ms tick). `D:2026-05-23` counts 2988 a531 writes in M0, but a later table in `D:2026-05-24` lists 1723. The notes do not reconcile them. The timer period and the trigger (per Mappls callback or per timer) are not recorded. (GAP-12). | NOTES-ONLY (wire), GAP  |

### 3.6 Continue flag, end of navigation, reroute, arrival

| Event                                     | What the OEM sends                                                                                                                                                        | Confidence        |
| ----------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------- |
| Normal                                    | status2 `'1'`                                                                                                                                                             | NOTES-ONLY (wire) |
| Before a BLE drop                         | status2 `'0'` for 2-3 frames right before each drop, and in the last frame of the ride capture. The next frame can return to `'1'`. 6 frames had `'0'` with status `'1'`. | NOTES-ONLY (wire) |
| Meaning of `'0'`                          | `NOTES.md` says "terminate navigation". `DISCOVERIES.md` says "one-shot hold hint before disconnect". See section 13. The code that sets `I1` is not recorded (GAP-13).   | conflict          |
| Reroute                                   | Status `'2'` for exactly one frame. At the same time `q0` jumped from 130 m to 645 m.                                                                                     | NOTES-ONLY (wire) |
| Arrival                                   | One frame: byte 2 `9`, status `'5'`, `p0` `0000M`, `q0` `0000M`. Then status `'5'` stayed for 710 frames (155 s).                                                         | NOTES-ONLY (wire) |
| After arrival                             | The OEM stopped sending a531 about 155 s after the arrival frame. One capture only.                                                                                       | NOTES-ONLY (wire) |
| Dialog "Destination reached, exit?"       | `A0.a0` is set with this dialog in `routing/f.run`.                                                                                                                       | NOTES-ONLY (code) |
| Count and spacing of any "nav end" frames | Not recorded (GAP-14).                                                                                                                                                    | GAP               |
| `A0.a0` reset                             | The source has no reset. Whether it resets on a new route or a new process is not recorded (GAP-15).                                                                      | GAP               |

## 4. Idle screen (nav slot without navigation)

- The OEM app has no idle clock, weather or music layout on the a531 slot in our notes. The producers with distance-unit byte `'C'` and `'*'` in `NOTES.md` belong to REDLINE. They are not OEM behavior.
- Observed once (ride): a531 stopped when navigation ended. a533 kept running. NOTES-ONLY (wire).
- Whether the OEM sends any a531 before the first route, or while only connected, is not recorded (GAP-16). The M0 capture had 1592 a531 frames with byte 2 `0x2E`. The notes do not say whether navigation was active then (no SIM, status `'0'`).

## 5. Type `'2'` call (a532)

| Item                                                 | Rule                                                                                                                                                                | Confidence              |
| ---------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------- |
| Senders                                              | Cellular: `CallReceiverBroadcast.d`. WhatsApp: `NotificationService.q`.                                                                                             | NOTES-ONLY (code)       |
| Bytes                                                | `0xA5`, `'2'`, bytes 2-21 caller text (20 chars, NUL padded), byte 22 source marker, byte 23 state, bytes 24-27 `0xFF`, checksum, `0x7F`.                           | NOTES-ONLY (code, wire) |
| Caller text                                          | Notes first say "phone number". Captured frames show a contact name for both calls. Which one the OEM sends when the contact is unknown is not recorded (GAP-17).   | NOTES-ONLY (wire), GAP  |
| Source marker                                        | `'N'` cellular, `'W'` WhatsApp.                                                                                                                                     | NOTES-ONLY (code, wire) |
| State byte                                           | `'1'` or `'2'`. WhatsApp path: `'2'` when `str2 == "2"`. Cellular path: `'2'` when `str2 != "2"` and the missed count `l` is not 0. The WhatsApp call frame shows `'1'`. The cellular state is not recorded. | NOTES-ONLY (code, wire) |
| Count                                                | 22 a532 frames in the ride. At least 2 calls: 1 cellular, 1 WhatsApp.                                                                                                    | NOTES-ONLY (wire)       |
| Repeat count, spacing, trigger (ring event or timer) | Not recorded (GAP-18).                                                                                                                                              | GAP                     |
| On answer                                            | Not recorded (GAP-19).                                                                                                                                              | GAP                     |
| On end                                               | `C0862u0` (call-cleared timer) sets `j0` (section 8). A "call ended" frame is not recorded (GAP-20).                                                                | GAP                     |
| Mute                                                 | `K.f` is true during a call. `NotificationService` skips processing while `K.f` is true. Where `K.f` is reset on the cellular path is not recorded (GAP-21).        | NOTES-ONLY (code)       |

## 6. Type `'4'` missed call (a534)

| Item                | Rule                                                                                                                                                                                                                | Confidence                                 |
| ------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------ |
| Senders             | `CallReceiverBroadcast.e` (cellular). `NotificationService` line ~729 (WhatsApp).                                                                                                                                   | NOTES-ONLY (code)                          |
| Bytes               | Byte 3 missed count (`K.k`). Bytes 4-5 literal `"Y1"`. Bytes 6-23 name, 18 chars, NUL padded. Byte 24 source marker `'N'` cellular or `'W'` WhatsApp. Bytes 25-27 `0xFF`. Value of byte 2 is not recorded (GAP-22). | NOTES-ONLY (code); `Y1` decode also (wire) |
| Count logic         | `K.k` increases once per missed call. A new increment needs `K.o + 1000 < now` (1 s debounce). `NotificationService.f` resets `K.k`. The reset trigger is not recorded (GAP-23).                                    | NOTES-ONLY (code)                          |
| Count on the wire   | 5 a534 frames in the ride.                                                                                                                                                                                          | NOTES-ONLY (wire)                          |
| Repeats and spacing | Not recorded (GAP-24).                                                                                                                                                                                              | GAP                                        |
| Byte-3 encoding     | Raw int or ASCII digit is not recorded (GAP-25).                                                                                                                                                                    | GAP                                        |

## 7. Type `'5'` message (a535)

| Item                     | Rule                                                                                                                                                                                                                                           | Confidence        |
| ------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------- |
| Senders                  | `IncomingSms.c` (SMS). `NotificationService.o` (WhatsApp and other apps).                                                                                                                                                                      | NOTES-ONLY (code) |
| Byte 3                   | `NotificationService.o`: `'N'` when `z` is true ("silenced"), `'Y'` when `z` is false. `IncomingSms.c` does not set it. The value is then the second char of the sender text. Notes call it advisory. What `z` tests is not recorded (GAP-26). | NOTES-ONLY (code) |
| Byte 4                   | Message count: `e.m0` for SMS, `K.m` for WhatsApp, `G` for other notifications. Encoding (raw or ASCII) is not recorded (GAP-25).                                                                                                              | NOTES-ONLY (code) |
| Bytes 5-24               | Sender name. 20 chars, NUL padded.                                                                                                                                                                                                             | NOTES-ONLY (code) |
| Byte 25                  | `IncomingSms.c`: literal `'N'`. `NotificationService.o`: the caller's `b` argument. Meaning is not recorded (GAP-27).                                                                                                                          | NOTES-ONLY (code) |
| Bytes 26-27              | `0xFF`. The code builds a `W`/`X`/`N` app marker for byte 26 and then overwrites it with `0xFF`. The marker never reaches the bike.                                                                                                            | NOTES-ONLY (code) |
| WhatsApp vs SMS vs other | Same frame type. Different count source (see byte 4).                                                                                                                                                                                          | NOTES-ONLY (code) |
| Rate limit               | `K.n` holds the last messaging notification time. The rule that uses it is not recorded (GAP-28).                                                                                                                                              | GAP               |
| Repeat count and spacing | Not recorded (GAP-29). 9 a535 objects were built in a failed-connect window in the ride. None reached the wire.                                                                                                                                | GAP               |
| Wire sample              | No a535 was captured on the wire. Layout comes from code only.                                                                                                                                                                                 | NOTES-ONLY (code) |

## 8. Type `'3'` status frame (a533)

Two senders exist in the code. Only the second was seen on the wire.

| Sender                   | Period                 | Template                                                                                                                |
| ------------------------ | ---------------------- | ----------------------------------------------------------------------------------------------------------------------- |
| `services/f` (TimerTask) | 1 s, 3 writes per tick | `?31Y`, bytes 4-6 `0xFF`, bytes 7-13 `"2111837"`, byte 14 `i0`, byte 15 `j0`, rest `0xFF`. **Never seen in a capture.** |
| `C0940y` (TimerTask)     | see GAP-30             | table below (used when `K.g` is false)                                                                                  |

Period of `C0940y`: `D:2026-05-24 handshake` says 1 Hz. `NOTES.md` says about 5 s. The wire shows 446 frames in M0 (about 0.4/s; a later table in the same notes lists 154) and 393 frames in the ride (about 0.4/s). Neither 1 Hz nor 3 per second fits the wire (GAP-30). Number of writers on the wire: one (the `C0940y` layout). NOTES-ONLY (wire).

| Byte  | Field                   | OEM rule                                                                                                                                                                                                                                                                                        | Confidence                            |
| ----- | ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------- |
| 0-1   | header, `'3'`           | constant                                                                                                                                                                                                                                                                                        | NOTES-ONLY (code, wire)               |
| 2     | `c.G[0]`                | Phone battery bucket as ASCII: `'3'` 75-100 %, `'2'` 50-74 %, `'1'` 25-49 %, `'0'` 0-24 %. Set by the BATTERY_CHANGED receiver in `androidx/appcompat/app/z.onReceive`. TFT set: raw percent from `c.H`. Default `c.G` is `"1N"` before the first broadcast.                                    | NOTES-ONLY (code, wire)               |
| 3     | `c.G[1]`                | `'Y'` charging, `'N'` not charging.                                                                                                                                                                                                                                                             | NOTES-ONLY (code, wire)               |
| 4-6   | `c.P`                   | 3 digits `%03d` from SharedPreferences. `0xFF` x3 if the value is 0. Observed constant `214` for the whole ride and did not track speed (0-10 km/h). The preference key is not recorded. Hypothesis: it is a stored user setting, such as a speed-alert limit, not live speed. Not verified (GAP-31). | NOTES-ONLY (code, wire), GAP          |
| 7     | `c.I`                   | Phone cell bars as ASCII `'1'`..`'3'`. `0x00` when `c.I` is `"0"`. Set by `B.onSignalStrengthsChanged` (5G NR: RSRP > -90 dBm → 3, > -105 → 2, > -120 → 1, else 0; other types: level >= 4 → 3, 3 → 2, 2 → 1, else 0).                                                                          | NOTES-ONLY (code); `0x00` also (wire) |
| 8-13  | `c.O`                   | `hhmmss` from `SimpleDateFormat("hhmmss")`. That is 12 h with no AM/PM. `0xFF` x6 if `"000000"`. Built at construction, so the wire time lags by about 1 s.                                                                                                                                     | NOTES-ONLY (code, wire)               |
| 14    | `i0` (SMS/notification) | `'N'` or `'Y'`. See the flag rule below.                                                                                                                                                                                                                                                        | NOTES-ONLY (code, wire)               |
| 15    | `j0` (call)             | Same encoding. When `K.g` is true: `e.u0 ? 'Y' : 'N'`. Stayed `'N'` in all 393 ride frames, including during 27 call events.                                                                                                                                                                    | NOTES-ONLY (code, wire)               |
| 16-20 | pad                     | `0xFF`                                                                                                                                                                                                                                                                                          | NOTES-ONLY (code, wire)               |
| 21    | `c.M`                   | Weather code 0-11 as a raw byte. Set by `C.r(String)`. Default 1 before the first weather reply. `K.g` true: `0xFF`.                                                                                                                                                                            | NOTES-ONLY (code, wire)               |
| 22    | `(int) c.N`             | Temperature byte. `ceil(9C/5+32) + 115`. Set by `C.q(String)`. Default 0 before the first reply. `K.g` true: `0xFF`.                                                                                                                                                                            | NOTES-ONLY (code, wire)               |
| 23    | literal 1               | Raw byte `0x01`. `K.g` true: `0xFF`.                                                                                                                                                                                                                                                            | NOTES-ONLY (code, wire)               |
| 24-27 | pad                     | `0xFF`                                                                                                                                                                                                                                                                                          | NOTES-ONLY (code, wire)               |
| 28-29 | checksum, `0x7F`        | section 1                                                                                                                                                                                                                                                                                       | NOTES-ONLY (code, wire)               |

Weather codes: 0 unknown, 1 sunny, 2 cloudy, 3 fog, 4 light rain, 5 thunder, 6 rain, 7 snow, 8 hail/sleet, 9 hot, 10 cold, 11 windy. The weather reply comes from the Mappls SDK. First reply came about 335 s after the start of the ride. The poll interval was about 568 s. (wire)

**Flag rule for bytes 14 and 15 (clear flags).** The setters are `IncomingSms` (sets `i0`), `NotificationService` (sets `i0`), `CallReceiverBroadcast` (sets `j0`) and `C0862u0` (call-cleared timer, sets `j0`). Our notes disagree on which value means "pending" (see section 13). Wire evidence: after an SMS event `i0` was `'Y'` for 3 heartbeats, then `'N'`. So `'Y'` = pending, `'N'` = none, on the wire. When the OEM sets `'Y'` in code and for how many frames in general are not recorded (GAP-32).

User note: the Gixxer SF 150 cluster does not show weather or temperature (Arjun's observation). The OEM app still sends them.

## 9. Type `'6'` rider hello (a536)

| Item               | Rule                                                                                                                                                                                                                                       | Confidence              |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----------------------- |
| Bytes              | `0xA5`, `'6'`, bytes 2-21 user name (20 chars, NUL padded), bytes 22-26 `0xFF`, byte 27 `'F'` or `'R'`, checksum, `0x7F`.                                                                                                                  | NOTES-ONLY (code, wire) |
| Name source        | `SharedPreferences("user_data").getString("name")`. Case handling is not recorded (GAP-33).                                                                                                                                                | NOTES-ONLY (code)       |
| When               | First tick (delay 0) of the `C0940y` timer after the notify subscribe. `A0.E()` also builds it.                                                                                                                                            | NOTES-ONLY (code)       |
| When, repeat       | 36 a536 frames in M0 over 5 connections. 21 in the ride, in bursts of about 6. Notes guess a periodic resend with 3 writes per tick. The resend rule is not recorded (GAP-34).                                                             | NOTES-ONLY (wire), GAP  |
| `'F'` vs `'R'`     | `K.s` true gives `'F'`. `K.s` is true when the connected cluster name differs from the saved `prev_cluster`. Else `'R'`. Set in `C0855q0.b` and `services/d`.                                                                              | NOTES-ONLY (code)       |
| Observed           | M0: `'F'` early, `'R'` later in the same capture. Ride: all `'R'`.                                                                                                                                                                         | NOTES-ONLY (wire)       |
| Effect on the bike | The bike starts a537 after the first a536. The bike drops the link if a536 does not arrive in about 26-35 s (seen with our own client, GixxerBridge, not with the OEM). Whether `'F'` and `'R'` change cluster behavior is not recorded (GAP-35). | NOTES-ONLY (wire), GAP  |

## 10. Type `'7'` from the bike (a537), as the OEM parses it

Parsers: six `onClusterDataRecev` subscribers (`HomeScreenActivity`, `NavigationActivity`, `RouteActivity`, `RiderProfileActivity`, `CreateProfileActivity`, `application/fragment/C`). All gate on the three-byte check in section 1. Confidence: NOTES-ONLY (code). Wire layout for our bike also (wire).

| Bytes | Field            | OEM parse                                                                                                                                                                                                                              |
| ----- | ---------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 2-4   | speed            | `Integer.parseInt(substring(2,5))` km/h                                                                                                                                                                                                |
| 5-10  | odometer         | `substring(5,11)` with leading zeros removed                                                                                                                                                                                           |
| 11-16 | Trip A           | 6 digits. Format `XXXXX.X` (`Float.parseFloat(first 5 + "." + last)`).                                                                                                                                                                 |
| 17-22 | Trip B           | same as Trip A                                                                                                                                                                                                                         |
| 23    | separator        | not used by the parser. Seen as `'N'`.                                                                                                                                                                                                 |
| 24    | fuel             | Petrol: `'1'`..`'6'` give 1-6 bars. Any other value gives 0 and triggers the "Low Fuel" speech alert. Also `unsigned(b) - 64` into field `K`. EV (`e-ACCESS`): `unsigned(b) - 64` in `U`. `U < 16` triggers "Low Battery".             |
| 25-27 | consumption      | 24-bit big-endian value `v`. Default (petrol, includes our bike): `((v >> 11) + (v & 0x7FF) / 2048.0) / 10` as km/L. Access-TFT / Burgman-TFT: `v / 10.0 / 2048.0`. `Energy Consumption` mode: `v / 10000.0`. No guard for `0xFFFFFF`. |
| 28-29 | checksum, `0x7F` | The code in our notes does not verify the checksum.                                                                                                                                                                                    |

Other OEM actions on a537: odometer deltas go to Realm every 12 ticks (about 60 s) and every 720 ticks (about 1 h). Rate on the wire: about every 5 s. The bike starts only after the first a536. NOTES-ONLY (code, wire).

Wire note for our bike (separate from the OEM code): bytes 26 and 27 were `0xFF` in all 159 ride frames. So the OEM default decode reads a fixed `0xFFFF` tail on this bike. What the OEM app shows for this field on our bike is not recorded (GAP-36). Our 2026-06 frame log shows byte 25 behaving like engine temperature. That finding is outside this file.

## 11. Text rules

| Rule                        | Value                                                                                                                                                                                                | Confidence              |
| --------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------- |
| a532 caller text            | 20 chars (bytes 2-21), NUL padded                                                                                                                                                                    | NOTES-ONLY (code, wire) |
| a534 name                   | 18 chars (bytes 6-23), after literal `Y1`                                                                                                                                                            | NOTES-ONLY (code, wire) |
| a535 sender                 | 20 chars (bytes 5-24), NUL padded                                                                                                                                                                    | NOTES-ONLY (code)       |
| a536 name                   | 20 chars (bytes 2-21), NUL padded                                                                                                                                                                    | NOTES-ONLY (code, wire) |
| Case                        | Captured a532 text is mixed case. So the OEM does not force upper case for a532. The a536 sample shows an all-upper-case name. The stored profile name is not known, so this is not a rule (GAP-37). | NOTES-ONLY (wire), GAP  |
| Character filter            | Not recorded (GAP-38).                                                                                                                                                                               | GAP                     |
| `+` removal (phone numbers) | Not recorded (GAP-39).                                                                                                                                                                               | GAP                     |
| Non-ASCII text              | The code uses `getBytes("UTF-8")`. Handling of multi-byte chars at the cut point is not recorded (GAP-40).                                                                                           | NOTES-ONLY (code), GAP  |
| Truncation point            | Padding to 22-24 chars, then forced bytes overwrite the tail. So the effective length is the number above. Whether the OEM cuts by chars or by bytes is not recorded (GAP-40).                       | NOTES-ONLY (code)       |

## 12. Connection lifecycle

| Step                                                    | OEM behavior                                                                                                                                                            | Source                                       | Confidence              |
| ------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------- | ----------------------- |
| Scan and connect                                        | `DeviceListingScanActivity.m(bleDevice)` calls `BleManager.connect(bleDevice, new C0855q0(...))`. The OEM uses FastBle.                                                 | `C0855q0`                                    | NOTES-ONLY (code)       |
| On connect (first pair)                                 | Set MTU. Save cluster name and MAC in `BLE_DEVICE` prefs. Set `K.s`. Broadcast `Intent("status")`. After 500 ms call `MyBleService.a(bleDevice)`.                       | `C0855q0.b`                                  | NOTES-ONLY (code)       |
| On connect (background reconnect, `HomeScreenActivity`) | Set MTU. Broadcast `closeDialogActivity`. Close the scan screen. After 500 ms call `MyBleService.a`.                                                                    | `C0855q0.b` (case 0)                         | NOTES-ONLY (code)       |
| Notify subscribe                                        | `MyBleService.a` subscribes to `0xFFF2`. Wire order in M0: MTU request, about 540 ms, CCC write, response, about 50 ms, a536 write, response, then a537.                | `MyBleService.a`                             | NOTES-ONLY (code, wire) |
| Bookkeeping                                             | A second delayed task saves MAC, name and the three UUIDs to Realm. It does not touch the wire.                                                                         | `androidx/emoji2/text/l` case 7              | NOTES-ONLY (code)       |
| Timers                                                  | The `C0940y` TimerTask starts when the connection-state event fires (`r.java`). First tick sends a536. Later ticks send a533. a531 comes from `A0.D` during navigation. | `C0940y`, `r`                                | NOTES-ONLY (code)       |
| Disconnect                                              | `C0855q0.c` (`onDisconnected`) has a reconnect path that uses `K.i` (the `BleDevice`). Retry count, back-off and scan fallback are not recorded (GAP-41).               | `C0855q0.c`                                  | NOTES-ONLY (code), GAP  |
| Keep-alive                                              | No separate keep-alive is recorded. a533 and a536 repeat on the wire (GAP-41).                                                                                                   | —                                            | GAP                     |
| Wire drops                                              | The ride had 2 real BLE gaps (209.4 s after a 32.8 s status-`'6'` block, and 7.4 s). Earlier "5 reconnects" was wrong.                                                  | `D:2026-05-24 Parallel-agent ride deep-dive` | NOTES-ONLY (wire)       |
| Process kill                                            | Android killed the OEM process during the ride. The BLE service restart path is not recorded (GAP-42).                                                                  | —                                            | NOTES-ONLY (wire), GAP  |
| Auth                                                    | No protocol-level auth was found. No frame carries subscription state.                                                                                         | `D:2026-05-24`                               | NOTES-ONLY (code)       |
| BLE bonding                                             | Whether the cluster needs an OS bond is not known (GAP-43).                                                                                                             | —                                            | GAP                     |

## 13. Conflicts with NOTES.md

Each item is a place where `NOTES.md` (or `DISCOVERIES.md`) disagrees with another note. This file follows the item marked "used here".

1. **Maneuver byte.** `NOTES.md` "What gets sent to the BIKE in `bytes[2]`" says the bike receives raw Mappls IDs. `DISCOVERIES.md` 2026-05-25 "Mappls maneuver ID ≠ Suzuki cluster byte" says `A0.C` translates to cluster bytes 1..52. Used here: translation. `NOTES.md` sections "Maneuver-ID → arrow-icon mapping", "App-side remap table", "Practical forging" and "Maneuver IDs — authoritative ic_step_N table" are stale. Gap IDs 9, 26-35 and others are not unsafe values; they are just inputs to `A0.C`.
2. **Continue flag (byte 24).** `NOTES.md` says `'0'` ends navigation. `DISCOVERIES.md` 2026-05-24 "Correction 4" says `'0'` is a short hint before a disconnect and later frames override it. Used here: the second.
3. **Status digits.** `NOTES.md` row for byte 23 leaves `'3'` and `'5'` as unnamed flags. `DISCOVERIES.md` 2026-05-24 ride entries name `'3'` via point and `'5'` destination reached. Used here: the second.
4. **Unit byte `o0`.** `NOTES.md` flags a possible unit swap bug at byte 22. `DISCOVERIES.md` "Correction 5" says no swap was seen in the ride. Used here: no swap seen; code check still odd.
5. **Checksum wording.** `NOTES.md` "Message types and structure" calls byte 28 an "XOR checksum". Elsewhere it gives the sum. Used here: sum (and inverted sum when `K.g`).
6. **a533 period.** `NOTES.md` says `C0940y` sends about every 5 s. `DISCOVERIES.md` says 1 Hz. Wire shows about 0.4/s. See GAP-30.
7. **a533 `f.java` template.** `NOTES.md` says `services/f` is a heartbeat that sends 3 frames per second. Wire never shows its template. See section 8.
8. **Flag values `i0` and `j0`.** `DISCOVERIES.md` 2026-05-23 (walk-back) says `'N'` means present. `DISCOVERIES.md` 2026-05-24 (a533 decode and ride deep-dive) says `'Y'` means pending. Used here: `'Y'` pending (wire, 3 frames after an SMS).
9. **MTU.** `NOTES.md` "Connection handshake" lists `requestMtu(65)` for a third-party client. The OEM wire request is 517. The bike answers 65.
10. **Rx and telemetry.** `NOTES.md` "Key implications" says the bike does not push live telemetry and the notify stream is a heartbeat. The same file later decodes a537 as full telemetry. `NOTES.md` "Where do the app's fuel/odo/trip values come from? (OPEN)" is stale.
11. **a537 bytes 25-27.** `NOTES.md` gives a 24-bit decode. Wire data for our bike shows bytes 26-27 always `0xFF`. See section 10.
12. **a536 name.** `NOTES.md` says "22-char name". Bytes 22-26 are forced to `0xFF`, so 20 chars remain.
13. **Idle frames.** `NOTES.md` lists `'C'` and `'*'` unit-byte producers next to OEM fields. They belong to REDLINE.

## 14. GAPS

43 numbered gaps. Each needs the OEM code (or a capture) to close.

| #   | Gap                                                                                                                | Section |
| --- | ------------------------------------------------------------------------------------------------------------------ | ------- |
| 1   | Meaning of the `int` argument of `MyBleService.f(bytes, int)`                                                      | 1       |
| 2   | MTU value in code (`J(0)`)                                                                                         | 1       |
| 3   | Is `vehicle_name`, BTID and `K.g` for code `BM11` really the default branch? Code `BM11` is absent from our notes. | 2       |
| 4   | How the OEM derives a model code beyond name index 1                                                               | 2       |
| 5   | Order of status checks in the `v0` chain                                                                           | 3.2     |
| 6   | Cluster text for status `'2'`, `'4'`, `'6'`                                                                        | 3.2     |
| 7   | When `f0` replaces `e0` in byte 2, and the `g0` next-step byte                                                     | 3.3     |
| 8   | 24 h ETA layout: `00HHMM` (OEM code) or `HHMM00` (REDLINE)                                                         | 3.5     |
| 9   | What selects 12 h or 24 h                                                                                          | 3.5     |
| 10  | Distance format from 10 km up                                                                                      | 3.5     |
| 11  | Rounding rule of `q0`                                                                                              | 3.5     |
| 12  | a531 timer period and trigger                                                                                      | 3.5     |
| 13  | Code that sets `I1` (byte 24)                                                                                      | 3.6     |
| 14  | Count and spacing of frames at navigation end                                                                      | 3.6     |
| 15  | Reset of `A0.a0` between routes                                                                                    | 3.6     |
| 16  | Any OEM a531 before the first route or while idle                                                                  | 4       |
| 17  | a532 text when the contact is unknown                                                                              | 5       |
| 18  | a532 repeat count, spacing, trigger                                                                                | 5       |
| 19  | a532 on answer                                                                                                     | 5       |
| 20  | a532 or other frame on call end                                                                                    | 5       |
| 21  | Reset point of `K.f` (cellular)                                                                                    | 5       |
| 22  | a534 byte 2                                                                                                        | 6       |
| 23  | Reset trigger of `K.k`                                                                                             | 6       |
| 24  | a534 repeats and spacing                                                                                           | 6       |
| 25  | Encoding of count bytes (a534 byte 3, a535 byte 4)                                                                 | 6, 7    |
| 26  | What `z` tests in a535 byte 3                                                                                      | 7       |
| 27  | a535 byte 25 meaning for the notification path                                                                     | 7       |
| 28  | Rule that uses `K.n`                                                                                               | 7       |
| 29  | a535 repeats and spacing                                                                                           | 7       |
| 30  | a533 period (1 Hz, 5 s or 0.4/s) and fate of the `services/f` template                                             | 8       |
| 31  | Source of a533 bytes 4-6 (stored setting or speed)                                                                 | 8       |
| 32  | General rule and frame count for `i0`/`j0` set to `'Y'`                                                            | 8       |
| 33  | Case handling of the a536 name                                                                                     | 9       |
| 34  | Rule for repeated a536                                                                                             | 9       |
| 35  | Cluster effect of `'F'` vs `'R'`                                                                                   | 9       |
| 36  | Display source of fuel economy on our bike                                                                         | 10      |
| 37  | Upper-case rule for names                                                                                          | 11      |
| 38  | Character filter                                                                                                   | 11      |
| 39  | `+` removal                                                                                                        | 11      |
| 40  | Cut by chars or bytes, multi-byte text                                                                             | 11      |
| 41  | Reconnect retry count, back-off, scan fallback                                                                     | 12      |
| 42  | Service restart after a process kill                                                                               | 12      |
| 43  | Bond requirement of the cluster                                                                                    | 12      |

Not covered at all by our notes: APK `versionName`/`versionCode` and signing certificate of APK-0523, and any OEM behavior of a newer APK version.
