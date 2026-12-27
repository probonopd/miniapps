# Hardware tuner on the PEAQ AI PONT (GTVU64PQ, `alimos`): what an unprivileged app can do

Question: can a user-installed, unsigned-by-the-vendor app on this device (Android 14, bootloader
locked, no root) show live DVB-C / DVB-S / DVB-T broadcast channels from the built-in tuner?

Short answer:

- **Driving the tuner hardware directly is impossible** for such an app. The raw `android.media.tv.tuner.Tuner`
  API needs signature|privileged permissions that only the system tuner service holds, and a locked retail
  device offers no way to become privileged.
- **Showing live broadcast through the system tuner service is architecturally open**: an unprivileged app can
  read the scanned channels from the standard TvProvider and ask a `TvView` to tune them; the system then runs
  the privileged input service on the app's behalf. This is the same mechanism `minitv` already uses to show the
  HDMI input. `minitvtuner` in this directory is built on that path.

The one thing that could not be proven end to end is the final tune of a real broadcast channel, because this
box has no aerial/cable attached and no channels have ever been scanned (TvProvider is empty). Everything up to
that point is backed by on-device evidence below.

## How the factory TV app tunes

The factory stack is a MediaTek / Changhong (Homwee ODM) DTV middleware:

| Role | Package | APK | Type |
| --- | --- | --- | --- |
| DVB-T/C/S tuner input service | `com.mediatek.dtv.tvinput.dvbtuner` | `/product/priv-app/DvbTvInputService/DvbTvInputService.apk` (44.6 MB) | PRIVILEGED, PRODUCT |
| ATSC tuner input service | `com.mediatek.dtv.tvinput.atsctuner` | `/system_ext/priv-app/AtscTunerInputService/` | PRIVILEGED |
| External inputs (HDMI/analog/composite) | `com.mediatek.tis` | `/system_ext/priv-app/MediatekTIS/` | PRIVILEGED |
| Anoki hybrid input service | `com.cltv.hybrid` (`com.iwedia.cltv`) | `/system_ext/priv-app/CommonLiveTvAow/` | PRIVILEGED |
| Live TV app ("TV Center") | `com.mediatek.tv.oneworld.tvcenter` | `/system_ext/priv-app/TvLivePlayer/TvLivePlayer.apk` | PRIVILEGED |

`dumpsys tv_input` registers the DVB tuner as input id
`com.mediatek.dtv.tvinput.dvbtuner/.DvbTvInputService/HW0`, backed by `TvInputHardwareInfo{id=0, type=2}`
(a tuner front end). The manifest declares three separate tuner inputs, one per standard:

```
<activity android:exported="true" android:name=".DvbTvInputServiceActivity" ...>
    <action android:name="android.media.tv.SetupActivity"/>
<service android:exported="true" android:name=".DvbTvInputService"  android:permission="android.permission.BIND_TV_INPUT" android:singleUser="true"/>   <!-- DVB-T -->
<service android:exported="true" android:name=".DvbcTvInputService" android:permission="android.permission.BIND_TV_INPUT" android:singleUser="true"/>   <!-- DVB-C -->
<service android:exported="true" android:name=".DvbsTvInputService" android:permission="android.permission.BIND_TV_INPUT" android:singleUser="true"/>   <!-- DVB-S -->
```

The service is granted exactly the privileged permissions that direct tuning requires (from
`dumpsys package com.mediatek.dtv.tvinput.dvbtuner`):

```
android.permission.ACCESS_TV_TUNER          (signature|privileged)
android.permission.ACCESS_TV_DESCRAMBLER    (signature|privileged)
android.permission.TUNER_RESOURCE_ACCESS    (signature|privileged)
android.permission.TV_INPUT_HARDWARE        (signature|privileged)
com.android.providers.tv.permission.WRITE_EPG_DATA / ACCESS_ALL_EPG_DATA
```

The tune flow itself lives in `com.mediatek.dtv.tvinput.dvbtuner.broadcastplayback.PlaybackSession.onTune(...)`:
the session talks to the native MediaTek tuner/OAD stack and renders into the surface the framework handed it.
Scanned services and EPG are written to the **standard** Android TvProvider (`content://android.media.tv`,
`android.media.tv.TvContract` is used across 31 classes in the APK), not a private database.

## Why direct hardware tuning is out of reach for a user app

`ACCESS_TV_TUNER`, `ACCESS_TV_DESCRAMBLER`, `TUNER_RESOURCE_ACCESS` and `TV_INPUT_HARDWARE` are all
`signature|privileged`. On this device the holder is the priv-app above, installed under `/product/priv-app`
and signed with the platform/vendor key. To gain them an app would have to be signed with that key *and*
listed in the privileged-app permission allowlist in the (read-only, verified) system partition. The bootloader
is locked, so there is no root, no Magisk, and no way to modify `/product` or `/system_ext`. There is no
unprivileged route to the `Tuner` API. (Confirmed earlier: this device refuses root; see the device note.)

## Why the delegated TvView path *is* open to a user app

The TV input framework is designed so an ordinary app never holds the tuner permissions: it uses a `TvView`,
and the system `TvInputManagerService` (which holds `BIND_TV_INPUT`) binds the privileged input service and
proxies tuning. Evidence this is really available here, not just in theory:

1. **The services are `exported="true"`** and gated only by `BIND_TV_INPUT`, which the *system* holds, not the
   app. The app calls `TvView.tune(inputId, channelUri)`; the system does the bind.
2. **No caller gate in the session.** `DvbTvInputService.onCreateSession` and `PlaybackSession.onTune` contain
   no `getCallingUid` / `checkCallingPermission` / `enforce*`. The only caller checks in the whole package are
   in the settings content provider (`ServiceListEdit`) and the CAM MMI stub, neither of which is on the
   view/tune path. So the session serves whatever client the framework connected.
3. **Channels are in the standard TvProvider**, readable with the ordinary `READ_TV_LISTINGS` permission
   (`prot=dangerous`, i.e. runtime-grantable, not signature). `content query --uri content://android.media.tv/channel`
   from an unprivileged shell succeeds (it returns no rows only because nothing is scanned yet).
4. **The scan screen is launchable by any app.** `DvbTvInputServiceActivity` (`action
   android.media.tv.SetupActivity`) is `exported="true"`; an app reaches it via
   `TvInputInfo.createSetupIntent()` and `startActivity`. The privileged scan then runs inside the factory
   activity and writes channels to TvProvider.
5. **Proof by analogy already shipping.** `minitv` already tunes the MediaTek HDMI input service
   (`com.mediatek.tis`, itself a PRIVILEGED priv-app) from an unprivileged install, via
   `tvView.tune(inputId, TvContract.buildChannelUriForPassthroughInput(inputId))`. The broadcast path is the
   identical call with `TvContract.buildChannelUri(channelId)` instead of a passthrough URI.

So the delegated path needs from the app only: `READ_TV_LISTINGS` (dangerous, grantable) and a `TvView`. No
signature permission is involved on the app side.

## The one unproven step, and what remains practical rather than permission-bound

- **TvProvider is empty** on this box: it is used as a Google TV streamer with no tuner signal. Before anything
  can be tuned, a scan must run via the exported setup activity, which needs a real DVB-T/C/S feed connected.
- **End-to-end tuning could not be observed** here for the same reason (no signal, no scanned channel). The
  remaining theoretical risk - that the MediaTek `PlaybackSession` rejects a non-system client at runtime
  despite having no static caller check - is low given (2) and the working HDMI analogy, but it can only be
  closed on a unit with an aerial/cable attached and channels scanned.

## Deliverable

`minitvtuner` (app id `org.minitv.tuner`) implements the delegated path end to end in code: enumerate tuner
inputs, read their channels from TvProvider, tune with `TvView`, zap with the remote, and launch the factory
scan screen when nothing is scanned yet. It builds without the Android SDK and does not touch `minitv`. See
`README.md`. A minimal *privileged* alternative (platform-signed priv-app with `ACCESS_TV_TUNER`) is the only
way to tune the hardware directly, and it is not installable on this locked device.
