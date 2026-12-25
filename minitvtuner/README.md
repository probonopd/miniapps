# minitvtuner

A live broadcast viewer for the device's built-in TV tuner (DVB-C/S/T or ATSC, whatever the hardware has), with the
same on-screen look as minitv: a black shutter while a channel comes up, a red no-picture screen when none arrives, a
slide-in channel list on OK, channel-by-number at the top, and the current programme on INFO.

It owns no tuner hardware and contains nothing vendor-specific. It reaches the tuner only through the standard
Android TV Input Framework (TIF): it enumerates the system's tuner inputs, reads their already-scanned channels, and
asks the system to tune them. The privileged system input service does the actual tuning. This is the only path open
to an app that a user installs on a locked device, where the `signature|privileged` tuner permissions are out of
reach, so the direct `android.media.tv.tuner.Tuner` API cannot be used.

## Scanning is done in Android settings, not here

This app does not scan for stations and cannot: scanning is a privileged operation owned by the tuner's input
service. Run the channel scan once from the Android TV settings (Channels / Channel setup, which opens the tuner
input's own setup screen), or let this app hand off to that same setup screen when it finds no channels yet. After the
scan, the channels appear in the system channel database and this app lists and tunes them.

## APIs it needs

The device must provide a TV tuner input through the TIF. The app uses only these public APIs:

| API | Use |
|---|---|
| `android.media.tv.TvView` | The surface that shows live TV. `TvView.tune(inputId, channelUri)` delegates tuning to the privileged system input service. |
| `android.media.tv.TvInputManager` | `getTvInputList()` to find the tuner inputs; `VIDEO_UNAVAILABLE_REASON_*` for the no-picture reasons (weak signal, tuning, buffering, ...). |
| `android.media.tv.TvInputInfo` | Identifies each input; `createSetupIntent()` opens the input's own scan/setup screen (the hand-off above). |
| `android.media.tv.TvContract` | Reads the scanned channels (`TvContract.Channels`, `buildChannelsUriForInput`, `buildChannelUri`) and the current programme (`TvContract.Programs`, `buildProgramsUriForChannel`). |
| `android.media.tv.TvContentRating` | Passed through on content-blocked events. |
| `android.permission.READ_TV_LISTINGS` | Runtime permission to read the channels and the programme guide. Requested on first start. |
| `CATEGORY_LEANBACK_LAUNCHER` / `CATEGORY_LAUNCHER`, `getLeanbackLaunchIntentForPackage` | Lists and starts the other apps on the system for the hold-OK launcher. |

Declared in the manifest: `READ_TV_LISTINGS`, `WAKE_LOCK`, and the features `android.software.live_tv`,
`android.software.leanback` and `android.hardware.touchscreen` (all `required="false"`).

## Keys

| Function | Keys |
|---|---|
| Channel list (menu) | OK, short press. The time shows at the bottom while the list is open. |
| Other apps on the system | OK, held about 2.5 s: the list fills with the launchable apps; a pick starts one. The default home app is not changed. |
| Channel up / down | Channel up/down, Up/Down, Page up/down |
| Channel by number | Number keys: the typed number is the channel's position in the list, counted from 1 (not the broadcast's own display number, which is not always present or sequential). The position and name show at the top; it tunes after a moment or with OK, Back cancels. |
| Current programme | INFO (or Guide): time, title and subtitle in the bottom bar for a few seconds. |
| Back | Closes the open list, else leaves the app. |

On a channel change the position and station name appear at the top and stay until the first picture is up, so a
channel that never starts keeps showing which one it is. Keys may be remapped through an optional
`/sdcard/minitv-keys.conf` (identity mapping without it), the same file minitv reads.

## Build

Built without the Android SDK: `javac` + D8 + apktool + a v1 signature, like the other mini apps. `minSdkVersion`
21, `targetSdkVersion` 27. The FreeSansBold font is fetched and bundled so the app looks like minitv. See
[`build.sh`](build.sh); the shared steps are in `../common`.

```sh
sh build.sh
adb install -r minitvtuner.apk
adb shell am start -n org.minitv.tuner/.MainActivity
```
