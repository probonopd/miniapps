# Tapo cloud and camera API

The requests minicam sends to the Tapo cloud and the cameras, and how they answer. Values marked "TC70" or "C212"
apply to those models.

## Account

| Step | Request | Notes |
|---|---|---|
| Login | `POST https://n-wap.i.tplinkcloud.com/api/v2/account/login` | Signed: `Content-MD5` (base64 MD5 of the body) and `X-Authorization: Timestamp=9999999999, Nonce=..., AccessKey=..., Signature=<hex HMAC-SHA1 over "md5\n9999999999\nnonce\npath">` (key pair in `Signer.java`) |
| Wrong region | the answer has no token but `appServerUrlV2` | log in again there |
| Email code | `.../getPushVC4TerminalMFA` sends it (MFAType 2), `.../checkMFACodeAndLogin` checks it | both signed |
| Refresh | `POST <accountBase>/` with `{"method":"refreshToken",...}` | unsigned; may rotate the refresh token, which is then stored again |
| Device list | `GET https://aps1-app-server.iot.i.tplinkcloud.com/v2/things?page=N&pageSize=100` | `Authorization: ut|<token>`; works for every region |

Each thing in the device list carries its region's server in `appServerUrlV2` (and `appServerUrl`), for example
`https://euw1-app-server.iot.i.tplinkcloud.com`. TLS chains end in TP-Link's private "TP-LINK CA P1"
(`assets/tplink-ca.pem`) or a public root.

## Requests to a camera (passthrough)

```
POST <thing's appServerUrlV2>/v1/things/<thingName>/services-sync
{"serviceId":"passthrough","inputParams":{"requestData":{"method":"multipleRequest",
  "params":{"requests":[{"method":"<method>","params":<params>}]}}}}
```

- **Use the thing's own region server.** Through another region's server, requests get lost again and again: HTTP
  400 `{"code":15006,"message":"... Thing is offline"}` or a timeout for cameras that are online, and 0.6 to 1.3 s
  per answer instead of 0.1 to 0.15 s.
- **Params in the compact form** `{"<module>":{"<section>":<data>}}`, reads as `{"<module>":{"name":[...]}}`. The form
  `{"wrapperList":[{"module","section","data"}]}` is refused: error -40101.
- A device error comes as `error_code` in the response: the camera is there. `15006 Thing is offline` and HTTP 408
  `12202 Device Request Timeout` come from the cloud, also while a camera restarts its picture (resolution switch)
  or is busy turning.

| Method | Params | Answer, behavior |
|---|---|---|
| `getSdCardStatus` | `{"harddisk_manage":{"table":["hd_info"]}}` | used as the "is it there" probe |
| `motorMove` | `{"motor":{"move":{"x_coord":"20","y_coord":"0"}}}` | relative; +x turns the view right, +y up; the camera turns at once, the answer comes after more than 10 s; at the end of the range: -64304 |
| `getPresetConfig` | `{"preset":{"name":["preset"]}}` | `preset.preset.id[]`, `.name[]` (strings) |
| `motorMoveToPreset` | `{"preset":{"goto_preset":{"id":"1"}}}` | |
| `addMotorPostion` (this spelling) | `{"preset":{"set_preset":{"name":"Position 3","save_ptz":"1"}}}` | saves where the camera points |
| `deletePreset` | `{"preset":{"remove_preset":{"id":["1"]}}}` | ids as strings in an array |
| `getDayNightModeConfig` | `{"image":{"name":"common"}}` | `image.common.inf_type`: `auto`, `off` (day, color), `on` (night, infrared) |
| `setDayNightModeConfig` | `{"image":{"common":{"inf_type":"auto"}}}` | |
| `getVideoCapability` | `{"video_capability":{"name":["main"]}}` (or `"minor"`) | lists: `resolutions`, `encode_types`, `frame_rates`, `bitrates`, `bitrate_types`, `qualitys`; flags `"1"`: `codec_switch_support`, `change_fps_support` |
| `getVideoQualities` | `{"video":{"name":["main"]}}` | `video.main`: `resolution`, `encode_type`, `frame_rate`, `bitrate`, `bitrate_type`, `quality`, `codec_switch_trigger`, ... |
| `setResolution` | `{"video":{"set_resolution":{"secname":"main","resolution":"1920*1080"}}}` | the camera switches within about 10 s and restarts its picture; the cloud answers 15006 or 12202 meanwhile |
| `setFrameRate` | `{"video":{"set_frame_rate":{"secname":"main","frame_rate":"65551"}}}` | value as in `frame_rates`: 65536 + frames per second; takes effect at once, the picture keeps running; only with `change_fps_support` |
| `setVideoEncodeType` | `{"video":{"main":{"encode_type":"H265","codec_switch_trigger":"auto"}}}` | answers OK in about 1 s; only with `codec_switch_support`; the camera's setting for everyone, recordings included |
| `setVideoQualities` | `{"video":{"main":{"quality":"5"}}}`, also with all fields | -40210: quality level, bitrate and bitrate type cannot be set |
| `setHDR` | `{"video":{"set_hdr":{"secname":"main","hdr":1}}}` | untested |
| `getAudioConfig` | `{"audio_config":{"name":["microphone"]}}` | `microphone`: `encode_type` (G711alaw), `sampling_rate` (8), `channels`, `volume`, `mute`, `noise_cancelling`; the name `"microphone_algo"` gives -40101 (TC70) |
| `setMicrophoneVolume` | `{"audio_config":{"microphone":{"volume":"100","noise_cancelling":"off"}}}` | volume as a string, 0 to 100; noise cancelling in the same request |
| thing `components` | `GET <server>/v1/things/<thingName>/components` | `component_list[].id`: `ptz` (motor), `noHubBatteryCam` (battery camera) |
| `preWakeUp` | `POST <server>/v1/things/<thingName>/services/qos0` with `{"inputParams":{},"serviceId":"preWakeUp"}` | wakes a battery camera; untested (no battery camera) |

### What the TC70 and the C212 offer

| | TC70 | C212 |
|---|---|---|
| Main stream resolutions | 1920x1080, 1280x720, 640x360 | 2304x1296, 1920x1080, 1280x720 |
| Codecs | H.264 | H.264, H.265, switchable |
| Frame rates | 1, 10, 15 (not changeable) | 15, 20, 25, 30 |
| Bitrates (kbit/s, read only) | 256, 512, 1024, 2048 | 256, 512, 1024, 2048 |
| Sub stream | 640x360, 64 to 512 kbit/s | |
| Microphone | A-law, 8 kHz | A-law, 8 kHz |

## The live view (relay)

1. `POST https://aps1-cipc-api.i.tplinkcloud.com/v2/relay/request` with the raw token (no `ut|`) and
   `{"deviceId":...,"streamType":0,"resolution":"HD","trackId":"preview-<id>",...}` -> `relayUrl`, `relayToken`,
   `relayIp`.
2. TLS to `relayIp:443` with the relay URL's host as server name (check the host name: a plain SSLSocket does not),
   then `POST <path>?<query>&retryTime=0` with `Content-Type: multipart/mixed; boundary=--client-stream-boundary--`,
   `X-token`, `X-Client-UUID`, `X-Track-Id`, `Keep-Relay: 3600`.
3. A control frame (multipart part, `application/json`):
   `{"type":"request","seq":1,"params":{"preview":{"audio":["default"],"channels":[0],"resolutions":["HD"]},
   "method":"get"}}`. `"HD"` is the main stream, `"VGA"` the sub stream (640x360).
4. The answer: `HTTP/1.1 200`, then endless parts separated by `--device-stream-boundary--`: `video/mp2t` (MPEG-TS)
   and `application/json` (a `"type":"response"` with an `error_code` other than 0 means no picture will follow).
   A session ends after an hour.

In the transport stream:

- **Video:** H.264 or H.265 without access unit delimiters; with Media3, `FLAG_DETECT_ACCESS_UNITS` is needed, or the
  player never finds a complete picture.
- **Sound:** G.711 on private stream types, `0x90` A-law (8 kHz) and `0x91` mu-law (16 kHz). With the microphone's
  noise cancelling on, a quiet room arrives as digital silence (only the codes 0xD5 and 0x55, values of 8 or -8);
  with it off, speech peaks at about 1,000 to 2,000 of 32,767 at volume 100.
- **Audio only:** there is no audio-only stream; a preview asks for exactly one of `HD` and `VGA`
  (`"resolutions":[]` is untested). G.711 at 8 kHz is 64 kbit/s, about 70 to 80 kbit/s with the TS framing.
- **Bandwidth:** TC70 at 1080p H.264: 0.8 to 1.8 Mbit/s (1.0 to 1.4 averaged over 5 s); C212 sub stream: about
  200 kbit/s.

## Talk (two-way audio)

Sound from this device's microphone to a camera's speaker, over a talk session of its own on the relay (set up like
the live view, with `trackId` `talk-<deviceId>`).

1. After the relay handshake, send one control part on `--client-stream-boundary--`:
   `{"type":"request","seq":1,"params":{"talk":{"mode":"aec"},"method":"get"}}`. `mode` `aec` runs the camera's echo
   cancellation.
2. The camera answers with a session id, in an `X-Session-Id` response header or a `session` field of its JSON
   answer. Every audio part must carry it.
3. Send the sound as parts on the same boundary, with **no trailing CR LF** after the bytes (unlike the JSON parts):

   ```
   --client-stream-boundary--
   Content-Type: audio/mp2t
   X-If-Encrypt: 0
   X-Session-Id: <session>
   Content-Length: <len>

   <MPEG-TS>
   ```
4. The sound is **G.711 A-law, 8 kHz, mono** (the format the camera's own microphone uses the other way), wrapped in
   MPEG-TS: one program, PMT on PID `0x1000`, an audio stream of private type `0x90` on PID `0x100`. Each 40 ms (320
   A-law bytes) is one PES packet (`00 00 01 C0`, a 5-byte PTS of `samples * 90000 / 8000`) split into 188-byte
   transport packets; the PAT and PMT go once, before the sound.
5. There is no stop message: talking ends by closing the session. The upstream sound is not encrypted
   (`X-If-Encrypt: 0`). The TC70 is reported to stop its video while talk is on; the C212 does not.

## Decoders

The relay stream needs a hardware decoder for its codec and size: an X96mini (Allwinner) decodes H.264 and H.265 up
to 6144x3160, a moto g34 both, an Echo Show 5 2nd gen (MT8163) H.264 up to 1080p only; there minicam plays a C212 at
2304x1296 through the sub stream.
