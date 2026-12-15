# Xiaomi Body Composition Scale S200: protocol for interoperability

What a client needs to read the Xiaomi Body Composition Scale S200 (models `xiaomi.scales.ms111` white, pd_id 19460, and `xiaomi.scales.ms113` dark gray, pd_id 19915; MiBeacon product IDs 0x45C9, 0x4C04, 0x4DCB) without the Xiaomi app or cloud, and to manage the users stored on it.

Notes on the markers:

- **seen**: verified with a real S200 by our own client (`blescan/S200.java`, `blescan/MiBeacon.java`) on an Android device.
- **inferred**: a conclusion that nothing states directly.
- **spec**: from the scale's published MIoT spec (miot-spec.org, model `xiaomi.scales.ms111` / `ms113`; its `gatt-access` field says what can be read, written or notified over BLE).
- Everything else is the documented behavior of the scale and of the official app (the Xiaomi app that manages it). "The official app" is named only where a behavior of that app is meant, for example that it holds the connection while its scale page is open.

No key, token, account ID or device address appears in this document. The two secrets a client needs are created when the scale is bound to a Xiaomi account; how to get them is outside this document. Nothing here changes them: they change only when the scale is removed from the account, bound again, or reset.

| Secret | Size | Used for |
|---|---|---|
| BLE key (bindkey) | 16 bytes | decrypting the scale's MiBeacon broadcasts |
| Token | 12 bytes | the login over GATT |

## 1. Broadcasts (no connection)

The scale advertises MiBeacon v5 frames in service data of UUID 0xFE95 (**seen**):

```
<frame control le16> <product id le16> <frame counter u8> [MAC 6, reversed] [capability] <payload>
```

Frame control bits: 0x0008 encrypted, 0x0010 MAC included, 0x0020 capability included, 0x0040 object included; version in bits 12..15 (5).

Encrypted payload = `ciphertext || ext counter (3) || tag (4)`, AES-CCM with:

- key = BLE key
- nonce (12) = MAC (6, as in the frame, i.e. reversed) + product id (2, le) + frame counter (1) + ext counter (3)
- associated data = the single byte 0x11
- tag length 4

Plaintext objects: `<object id le16> <length u8> <value>`.

| Object | Value | Meaning |
|---|---|---|
| 0x4E16 | 9 bytes: `<profile u8> <weight u32le, kg*100> <time u32le, Unix seconds>` | weigh-in. Plausible weight 1.00..300.00 kg |
| 0x6623 | 1 byte | status, in bursts every few hours (**seen**: a 0x5B10 frame, then 0x5950 frames with this object, the frame counter going up with each) |

**Seen**: the scale advertises all the time (frame control 0x5910, no objects). A finished weigh-in shows as:

1. the weigh-in broadcast (0x5940 with object 0x4E16), repeated for about a second
2. the frame counter going up by one, in every frame from then on
3. frames with control 0x5B10 for a few minutes

Nothing comes before the measurement is finished. What reliably follows a weigh-in (**seen**) is the scale asking for a connection: frames with the solicited bit (frame control 0x0200, i.e. 0x5B10) for minutes. Before each status burst it asks for some seconds as well, and the status frames (0x6623) follow. The frame counter alone does not mark a weigh-in: it also goes up in the status bursts (0x6623), during which the scale takes no connection (**seen**: every session started by one failed, and one left the scale stuck). On our receiver the weigh-in broadcast was missed for three weigh-ins one morning and received later the same day; such a weigh-in stays on the scale and is read at the next session.

## 2. GATT

Service 0xFE95; all four characteristics use the Bluetooth base UUID `0000xxxx-0000-1000-8000-00805f9b34fb`. The official app needs 001A and 001B discovered before it sends any request.

| Name | UUID | Use |
|---|---|---|
| LOGIN | 0x0010 | login commands and result |
| AUTH | 0x0019 | MTU probe, login values |
| CMD | 0x001A | encrypted requests to the scale |
| PROP | 0x001B | encrypted results and events from the scale |

All writes are write-without-response. All replies come as notifications.

Setup order (**seen**; deviating from it lost about half the logins in the reference):

1. Discover services, request MTU 247 (Android otherwise stays at 23; the official app requests 247 too, with auto-connect off).
2. Enable notifications on AUTH, CMD, PROP (CCCD 0x2902 = 01 00).
3. MTU probe:
   - write LOGIN `a4`
   - AUTH notifies `00 00 04 00 <x...>`, answer AUTH `00 00 05 00 <x...>`
   - AUTH notifies `00 00 04 01 <y...>`, answer AUTH `00 00 05 01 <y...>`
   - The length of that second notification is the largest value the scale takes (max value).
4. Wait 200 ms, enable notifications on LOGIN, wait 50 ms.

## 3. Value framing (AUTH, CMD, PROP)

Sending a value with a tag (always framed, even when it fits one parcel):

```
-> 00 00 00 <tag> <parcel count le16>
<- 00 00 01 01                       (ready)
-> <parcel no le16, from 1> <up to max value - 2 bytes>    (all parcels back to back)
<- 00 00 01 00                       (received)
```

Receiving: either direct `00 00 02 <tag> <data>`, answered with `00 00 03 00`, or framed as above in the other direction (announce, the client answers `00 00 01 01`, parcels, the client answers `00 00 01 00`).

Tags:

| Tag | Meaning |
|---|---|
| 0x00 | encrypted data (CMD, PROP) |
| 0x0A | login info |
| 0x0B | random key |
| 0x0C | remote info |
| 0x0D | remote key |

## 4. Login (Xiaomi standard auth, auth type 4)

```
-> LOGIN  24 00 00 00
-> AUTH   value tag 0x0B: rand (16 random bytes)
<- AUTH   value tag 0x0D: remote key (16)
<- AUTH   value tag 0x0C: remote info (32)
   keys = HKDF-SHA256(ikm = token, salt = rand || remote key, info = "mible-login-info", length 64)
   dev key = keys[0..16], app key = keys[16..32], dev iv = keys[32..36], app iv = keys[36..40]
   check remote info == HMAC-SHA256(dev key, remote key || rand)   (fails: wrong token)
-> AUTH   value tag 0x0A: HMAC-SHA256(app key, rand || remote key)
<- LOGIN  21 00 00 00   (logged in; anything else: rejected)
```

A wrong token fails the HMAC check; the session cannot continue after it. The login only reads the token; it never changes the token or the BLE key.

## 5. Encrypted messages

A value with tag 0x00 on CMD (to the scale) or PROP (from the scale):

```
<counter le16> <AES-CCM ciphertext || tag (4)>
nonce (12) = iv (4) || 00 00 00 00 || counter (le32)
no associated data
```

- Client to scale: app key and app iv. The counter starts at 0 and goes up by 1 per request.
- Scale to client: dev key and dev iv, with the counter taken from each value.

Plaintext (MIoT spec over BLE):

```
<0x2000 | length le16> <tid le16> <op u8> <body>
```

Here length counts the whole plaintext; tid starts at 1 and goes up per request, and results carry the request's tid.

| Op | Direction | Meaning |
|---|---|---|
| 0x00 | to scale | set properties |
| 0x01 | from scale | set result |
| 0x02 | to scale | get properties |
| 0x03 | from scale | get result |
| 0x04 | from scale | property changed (pushed) |
| 0x05 | to scale | action: `<siid u8> <aiid u8> <n u8> <n params>` |
| 0x06 | from scale | action result: `<status le16>` then, if more follows, `<n u8> <n params>` (status 0 = success) |
| 0x07 | from scale | event (pushed): `<siid u8> <eiid u8> 00 <n u8> <n params>` |
| 0xF0 | both | hello / protocol exchange, empty body; the scale answers with the same tid |

Get properties (op 0x02) body: `<n u8>` then n times `<siid u8> <piid le16>`.
Get result (op 0x03) body: `<n u8>` then n times `<siid u8> <piid le16> <status le16>` followed, when the status is 0, by `<type << 12 | length le16> <value>`. (The 2-byte piid is **inferred** from the 2-byte piids everywhere else; devices on an older protocol version use one byte.)

Parameter: `<piid le16> <type << 12 | length le16> <value, little-endian>`.

| Wire type | Value type | Size |
|---|---|---|
| 0x1 | Uint8, Bool | 1 byte |
| 0x3 | Uint16 | 2 bytes |
| 0x8 | Int64 / Uint64 | 8 bytes |
| 0xA | String | ASCII, up to 1024 bytes |

The spec's value type codes, for reference: Bool 0, Uint8 1, Int8 2, Uint16 3, Int16 4, Uint32 5, Int32 6, Uint64 7, Int64 8, Float 9, String 10.

Send the hello lazily: once, right before the first request (the official app does the same). There is no subscribe message and none is needed: once logged in, the scale sends its events (op 0x07) and property changes (op 0x04) by itself. Requests are strictly serial in the official app: one in flight at a time.

## 6. Spec map

Every value the scale has, from the spec, with what the official app does with it. Access is the spec's BLE access: R read (get), W write (set), N notify (comes in events). Action parameters are written; event parameters are received. Weights on the wire are kg*100 in everything the official app sends and receives regardless of the display unit (the spec's description of 4.8 says 0.1 kg; kg*100 is what the scale accepts, **seen** for 5.3, 5.4 and 6.1).

### Properties

| siid.piid | Name (spec) | Type | Access | Values | Official app |
|---|---|---|---|---|---|
| 1.1 | manufacturer | string | R | | not used |
| 1.2 | model | string | R | | not used |
| 1.3 | serial-number (device ID) | string | R | | not used |
| 1.4 | firmware-revision | string | R | | read on its About page |
| 1.5 | serial-no | string | R, N | | read on its About page (1.4 and 1.5 as one two-item get) |
| 2.1 | unit | uint8 | R, W, N | official app: 1 kg, 2 lb, 3 jin; spec: 0 kg, 1 half kilogram (jin), 2 pound | written (only ever written, never read); 7.1 "unit" uses the official app's codes |
| 2.2 | current-time | uint32 | W, N | Unix seconds | not used (the official app sets the clock through 7.1) |
| 3.1 | duid | uint8 | | 0..255 | only for gateway reports (3.1022) |
| 3.2 | weight | uint32 | | | as above |
| 3.3 | UTC time | uint32 | | | as above |
| 4.1 | miid (account ID) | int64 | N | | action parameter |
| 4.2 | user-id (duid) | uint8 | N | 0..255 | action parameter |
| 4.3 | is-owner | bool | N | | action parameter |
| 4.4 | user-type | uint8 | N | 1 primary, 2 virtual (family member), 3 visitor | action parameter |
| 4.5 | user-age | uint8 | N | 1..130 years | action parameter |
| 4.6 | user-sex | uint8 | N | 1 man, 2 woman | action parameter |
| 4.7 | user-height | uint8 | N | 20..250 cm | action parameter |
| 4.8 | user-weight | uint16 | N | target or base weight, kg*100 | action parameter |
| 5.1 | work-mode | uint8 | W, N | spec: 0 normal, 1 baby, 2 balance, 3 visitor, 4 once; the official app adds 5 enter regular (start or restart the regular measurement) | written (never read) |
| 5.2 | work-status | uint8 | N | see the events | event parameter |
| 5.3 | work-data | uint16 | N | weight, or the balance time in seconds | event parameter |
| 5.4 | weight-result | string | N | `miid,duid,weight,status,time` | event parameter |
| 6.1 | offline-data | string | N | records, see Events | event parameter |
| 6.2 | idx-string | string | N | `idx,idx,...` | action parameter |
| 6.3 | data-num | uint8 | N | 0..255 | action result |
| 7.1 | json-string | string | N | section 7.3 | action parameter |
| 7.2 | offline-msg-cnt | uint8 | N | stored weigh-ins | action result |
| 7.3 | sn | string | N | serial number | action result |
| 7.4 | mac | string | N | Bluetooth address (**do not log**) | action result |
| 7.5 | firmware-version | string | N | | action result |
| 7.6 | battery-status | uint8 | **R**, N | 0 enough, 1 low, 2 very low | action result and event |
| 8.1 | share-user-list | string | N | JSON array of account ID strings | action parameter |
| 9.1 | battery-level | uint8 | (none) | 0 normal, 1 low, 2 very low | not used |
| 9.1004 | status | uint8 | cloud R, N | 0 normal, 1 low, 2 very low | not used (cloud side) |

Units allowed per model (by the official app): `ms106` and `ms112` kg and jin; `ms111` and `ms113` kg and lb; `ms114` kg only (the unit sent in 7.1 is forced to 1 for it). The unit only changes the display on the scale and in the official app; the display factors are lb = kg x 2.2046226 and jin = kg x 2.0. The unit is written when the user saves the choice in the settings, at the start of a "once" measurement, and inside every 7.1.

### Battery

There is no battery percentage anywhere, only the three states 0 enough, 1 low, 2 very low. Over BLE they can be had three ways:

- **read** property 7.6 (get, op 0x02): needs nothing else and changes nothing. Our client does this in every session and reports it in the session status (**seen** whether it works: see the status after the next session).
- the 7.1 result, piid 6 (needs 7.1, which writes the user list and the clock)
- event 7.1, which the scale sends when the state changes (the official app subscribes to it)

### Actions

| siid.aiid | Name (spec) | Parameters | Result | Meaning |
|---|---|---|---|---|
| 4.1 | update-user | 4.1..4.8 | | add or update one user |
| 4.2 | del-user | 4.1, 4.2 | | delete one user (fire and forget in the official app) |
| 4.3 | update-weight | 4.1, 4.2, 4.8 | | set the user's base weight (kg*100) |
| 4.4 | switch-current-user | 4.1, 4.2 | | switch the current user |
| 5.1 | wakeupDevice | none | | not in the spec; never used |
| 6.1 | request-offline-data | none | 6.3 | stored weigh-ins follow as event 6.1; a missing or failed reply counts as 0 |
| 6.2 | confirm-offline-data | 6.2 | | acknowledge, and so delete, stored weigh-ins; a failed 6.2 is only logged |
| 7.1 | sync | 7.1 | 7.2..7.6 | user list, unit and clock (section 7.3) |
| 8.1 | del-share-users | 8.1 | | delete the users of accounts whose sharing ended |

4.1 update-user parameters in detail:

| piid | Type | Content |
|---|---|---|
| 1 | Int64 | miid, the account ID of the profile owner |
| 2 | Uint8 | duid |
| 3 | Bool | owner: true if the sending account owns the scale (not shared-in) |
| 4 | Uint8 | type (section 7.1) |
| 5 | Uint8 | age in years, computed at send time |
| 6 | Uint8 | sex, 1 male, 2 female |
| 7 | Uint8 | height in cm |
| 8 | Uint16 | target weight, kg*100; 0 for the visitor |

8.1 carries a JSON array of account ID strings, without the sender's own ID and without duplicates. Deleting by account implies all its duids (**inferred**).

### Events

| siid.eiid | Parameters |
|---|---|
| 3.1022 gateway offline report | 3.1 duid, 3.2 weight, 3.3 time (for Xiaomi gateways; not seen over our connection) |
| 9.1001 low battery, 9.1035 battery change | none / 9.1 (spec only; not seen) |
| 5.1 baby | 1 mode, 2 status (0 first, 1 first done, 2 second, 3 second done, 4 baby weight, 5 timeout, 6 overweight), 3 weight (kg*100) |
| 5.2 balance | 1 mode, 2 status (0 began, 1 done, 2 timeout, 3 overweight), 3 duration in seconds |
| 5.3 live | 1 mode Uint8, 2 status Uint8, 3 weight Uint16 (kg*100) |
| 5.4 finished | 4 String `miid,duid,weight,status,time` (**seen** on piid 4) |
| 6.1 stored | 6.1 String: records `idx,miid,duid,weight,status,time` joined by `_` |
| 7.1 battery | 7.6: 0 enough, 1 low, 2 very low |

An event arrives as a list of (piid, value) pairs. The official app subscribes to 5.3, 6.1 and 7.1 on connect, and to 5.4 on its measure pages.

5.3 live status: 0 unstable, 1 stable, 3 overweight (lock at 150.00 kg), 4 timeout, 5 small object. A 5.3 with status 0 and weight above 0 means someone stepped on (the official app opens its measure page on it, with a 1 s debounce); weight 0 with status 0 is ignored; a drop of the weight to 0 after it was above 0 means the person stepped off.

Baby flow (work mode 1): the adult weighs first (5.1 status 0, 1), then the adult holding the baby (2, 3); status 4 carries the final baby weight, subtracted on the scale. Timeout in the official app: 60 s. Balance flow (work mode 2): 5.2 reports the balance time in seconds; timeout 20 s. Regular, visitor and once measurements: 30 s.

Weigh-in status in 5.4 and 6.1:

| Status | Meaning |
|---|---|
| 0 | matched to one user (exact) |
| 1 | matched, weight only (impedance measurement failed) |
| 2 | nobody matched (miid 0, duid 0) |
| 3 | matched, but the user info is invalid |
| 4 | several users match |
| 7 | overweight |

**Seen**: 5.4 and 6.1 arrive as described. There may be several 6.1 events; collect records until their number equals the count from the 6.1 action result. The records carry no impedance field. The official app treats status 0 with miid above 0 as matched and everything else as unclaimed, and asks the user to assign unclaimed weigh-ins; a status 7 in 5.4 is ignored.

Body composition: no impedance, fat or muscle value is exchanged in any of these messages. The official app computes only the following from the weight and the user's height and sex (one decimal):

- BMI = weight / (height/100)^2
- standard weight = (height - 80) * 0.7 for sex 1, (height - 70) * 0.6 otherwise

## 7. Users on the scale

### 7.1 Identity and fields

A user on the scale is the pair (mid, duid):

- **mid**: the account ID (Int64) the profile belongs to.
- **duid**: a per-scale user number (Uint8). The official app takes it from the vendor cloud; for a client of its own, any number unique on the scale works. 1..255 are users, 0 is the visitor.

The "master" profile is the one whose owner is the sending account. For the scale the only hint is the top-level `duid` of the 7.1 JSON (section 7.3).

| Field | Values |
|---|---|
| type (ut) | written by the official app: 1 = an account's own (master) profile, 2 = other family member (babies included), 3 = visitor. Values 0 and 4 exist in its enum but are never sent |
| sex | 1 male, 2 female |
| age | whole completed years, computed by the phone at send time from the birth date. The scale does not age users; the age is re-sent with every 7.1. Body composition is valid for 6..80; a master profile needs at least 14 |
| height | cm, integer, Uint8. Body composition is valid for 90..220 (the official app's pickers default to 170 cm, and 40 cm for a baby) |
| target / base weight | kg*100 (Uint16, 0..655.35); the official app limits input to 0.1..150.0 kg; 0 for the visitor |
| owner | true if the sending account owns the scale (not shared-in) |
| limit | the official app says 255 users; no limit on the scale is known |

The base weight is what lets the scale tell users apart (**inferred** from statuses 2 and 4). The official app keeps it current by sending 4.3 with the new weight after every weigh-in it stores (also after deleting a record).

### 7.2 Storing users

Two ways, both used by the official app:

- **The whole list with 7.1**, sent on every connect (and again after edits). This is how the master profile reaches the scale.
- **One user with 4.1** (add or edit), **4.2** (delete), **4.3** (base weight), **4.4** (current user). Creating a new master profile sends no 4.1 (it goes in the next 7.1); editing any profile sends 4.1. 4.4 is sent when the user selected in the app changes, and after a successful 7.1 if the current user is not the master (**inferred**: it tells the scale which profile is current; the scale identifies the weighing user itself).

The visitor: write work mode 5.1 = 3, then 4.1 with duid 0, type 3, target 0. Visitor weigh-ins are not stored. Leave with work mode 0 (work mode 0 is also written when leaving any special measure page).

The official app keeps the list of users in the vendor cloud, not on the scale.

Whether 7.1 replaces the scale's list or merges into it is not visible. It always sends the complete list with its count, so **inferred**: replace.

### 7.3 The 7.1 JSON

Compact, keys in this order:

```
{"mid":<own account id>,"duid":<duid of the master entry, else 0>,"uc":<entries in ud>,"ow":<1 owner, 0 shared>,
 "unit":<1 kg, 2 lb, 3 jin>,"time":<Unix seconds, UTC>,
 "ud":[{"duid":<n>,"ut":<type>,"age":<years>,"sex":<1|2>,"hi":<cm>,"wt":<target kg*100>}, ...]}
```

The official app sends `mid` as a number; another open client sends it as a string. The list holds every profile on the scale (own, family, shared-in); there is no hash or checksum, and no chunking or size limit at this level. The top-level `duid` is the duid of the entry whose owner is its own account; if several qualify, the last in the list wins.

7.1 result parameters:

| piid | Meaning |
|---|---|
| 2 | number of stored weigh-ins |
| 3 | serial number |
| 4 | MAC (**do not log**) |
| 5 | firmware version |
| 6 | battery: 0 full, 1 low, 2 empty |

Other piids are ignored. Success is action status 0. If 7.1 fails, the official app resends it once; a second failure gives up.

### 7.4 When 8.1 is sent

8.1 (delete the users of accounts whose sharing ended) is sent by the official app after a 7.1 whose result reports no stored weigh-ins, or after all stored weigh-ins were handled (6.1 events received, stored elsewhere, 6.2 sent). It carries the account IDs whose sharing was canceled (own ID excluded, no duplicates); the list of canceled shares comes from the vendor cloud, which is told afterwards. A client without sharing never needs it.

### 7.5 Reading users back

Not possible. There is no get on siid 4 or 7, and no result carries a user list:

- the 7.1 result is only the parameters above
- 4.x results only say success
- the only properties the official app ever reads are 1.4 and 1.5

The scale is write-only for users; the user list lives with the client (in the official app: the vendor cloud). Closest substitutes:

- keep your own list and send it with 7.1 on every connect
- see which (miid, duid) the scale matched in each 5.4 or 6.1 record
- the 7.1 result gives serial number, MAC, firmware, battery and the number of stored weigh-ins

## 8. Time

- **The official app sets the clock only through 7.1 `time`**: Unix epoch seconds, UTC. There is no time zone or offset field. It is sent on every user-list sync (every connect, and after user edits that trigger a re-sync).
- **The spec also has property 2.2 current-time** (uint32 Unix seconds, write and notify), which sets the clock without touching the user list. The official app never uses it. **Seen**: set with op 0x00 (`01 02 0200 0450 <u32le>`), answered with status 0.
- **Seen**: after the clock is set, the scale moves the times of all the weigh-ins it stores to the new clock, all by the same amount. A client that already read them with their old times gets each one again with the real time.
- **Seen**: after each clock set the scale also saved its newest weigh-in once more under the new time and asked for a connection to hand it over. A client that sets the clock in every session makes a loop of sessions; set it once at most.
- **Record times** in 5.4 and 6.1 are Unix seconds from the scale's own clock. The official app shows them in the phone's local time zone and applies no offset.
- **Inferred**: the scale free-runs from the last 7.1 time and stamps records with that clock; the official app does not detect an unsynced clock.
- **Seen**: a scale that has never received 7.1 counts from 1970 since its batteries went in. A client that does not send 7.1 must map times itself. Ours takes the newest stored record as "now at the session" and shifts the rest by the same offset (`S200.realTimes`); a 5.4 received live is stamped with the receive time.

## 9. Sessions

### What the official app does

- **Connecting:** timeout 16 s for the first attempt and 9 s for later ones; up to 2 reconnects 2 s apart (on connection errors, and when the link drops while the app is in the foreground). The official app does no scanning of its own; it connects to the known device.
- **After connecting:** subscribe to events, hello, 7.1 (list, unit, time; resent once on failure), then 4.4 if the app's current user is not the master. If the 7.1 result reports stored weigh-ins, 6.1 follows (events collected until the count is reached), then 6.2 with their indexes, sent only after the records were stored elsewhere (uploaded to the vendor cloud), for the indexes stored; nothing is acknowledged for records that were not stored. Then 8.1 (section 7.4). 6.2 is the only acknowledgment: there is no delete-all call, and the scale is expected to delete acknowledged records (**inferred**).
- **Holding the connection:** the connection stays up for as long as the official app's scale page is open in the foreground; it disconnects in the background and when the page closes. Live 5.3 and finished 5.4 events simply arrive on that connection; nothing is sent to start a measurement.
- **Measure pages:** the official app waits 30 s for a regular, visitor or once measurement, 20 s for balance and 60 s for baby. Regular and visitor measurements are started by writing the work mode.

### What our client does (`S200.java`), and why it differs

| Step | Ours | Why |
|---|---|---|
| Announce | at once from a new weigh-in broadcast (weight and scale time), without connecting | the earliest the final weight is known; the ~24 repeats are recognized by their identical content |
| Trigger | the scale asking for a connection (frame control bit 0x0200, frames 0x5B10) for 20 s without a status frame (0x6623) following, or a new weigh-in broadcast (0x4E16); one session per period of asking | after a weigh-in the scale asks for minutes, before a status burst only seconds; the weigh-in broadcast came once in two weeks (**seen**); the frame counter also changes in status bursts, when connections fail and can leave the scale stuck (**seen**) |
| Safeguards | no session in the first 60 s after Bluetooth starts (it waits for the next frame); after a failed session, none until the next weigh-in | a connection into Bluetooth's own start once crashed it |
| Session | hello, 6.1 and the 6.1 events, store them on flash, 6.2 (acknowledge, the scale deletes them), get 7.6 (battery), then disconnect, waiting for the disconnect before closing | closing at once left the link up, reconnected by the stack and keeping the scale awake |
| Writes | only 6.2; not the clock (2.2), none of 7.1, 4.x, 8.1 | the scale keeps asking for a connection while it holds unacknowledged weigh-ins (**seen**: every 30 s); after each clock set it saved its newest weigh-in again and asked again, a loop (**seen**) |

Live readings (5.3) are not caught: they go only to a client that is logged in while the person stands on the scale, and nothing announces a weighing before it ends. Holding a connection all the time would mean radio traffic every 30 to 50 ms and keep the scale from sleeping (**seen**: still connected after 5 minutes), so it is not done.

**Seen**: after failed connection attempts a scale can stop advertising for hours ("stuck"; taking out the batteries helps). Our client warns only when the scale stays silent for 70 minutes after one of our own failed attempts, so carrying the scale elsewhere does not raise it.

One client at a time: whoever sends 6.2 deletes the stored weigh-ins for everyone else.

## 10. Open questions

- Does 7.1 replace or merge the user list?
- Does the scale delete records on 6.2 by itself?
- How close to the base weight must a weight be to match a user?
- Why does the scale take no connection during a status burst, and what exactly leaves it stuck after a failed attempt?
- What does the 5.3 parameter 1 (mode) contain?
