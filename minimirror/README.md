# minimirror

The picture of the camera on the whole screen, like a mirror, on a TV box with a USB camera or on a phone (Android
7.0 and newer). No sound, no network, no recording (yet).

- **Camera:** an attached (USB) camera before the device's own, else the front camera. Plugged in later, it is
  picked up by itself; when another app holds it (minicall during a call), minimirror says so and takes it back as
  soon as that app lets go. It releases the camera as soon as it leaves the screen.
- **Quality:** the largest size the camera delivers at 25 frames per second or more (a USB camera often offers a
  larger one only at a few frames per second), at the highest steady frame rate the camera offers for it. The frames
  go from the camera into a TextureView: the device's camera stack decodes them (on the X96mini the hardware
  MJPEG decoder), the GPU scales, turns and mirrors them, and no frame passes through the app's code. The picture
  keeps its proportions (black bars where the screen's differ).
- **Menu:** OK on the remote, or a tap on a touch screen, opens minitv's channel list (the shared `org.miniapps.ui`
  code) on the left: "Spiegelbild" turns mirroring on and off (on by default, as in a mirror), "Auflösung" lists the
  camera's sizes with their frame rates, the best at the top, then every setting the camera has (below). Up and Down
  move, OK chooses or opens a setting's values, Left and Right change the selected setting in place, Back goes up
  one list; it closes by itself after 15 s.
- **Camera settings:** all that the camera offers, from two sources, each only where it exists:
  - Android's camera stack: digital zoom, exposure compensation, white balance, focus mode, anti-flicker, effects
    (only those with more than one choice).
  - The camera's own controls from its kernel driver (V4L2; for a USB camera uvcvideo): brightness, contrast,
    white balance, exposure, focus, pan, tilt, zoom and whatever else the camera reports, with its ranges, steps and
    menu entries. Nothing is specific to one camera model: the list is what the driver says. Known controls get
    German or English names; others keep the driver's. A setting that an automatic currently overrides (manual
    focus while autofocus is on) says so. "Exposure, Auto Priority" ("Weniger Bilder bei wenig Licht") is what
    makes a webcam drop to 15-24 frames per second in a dim room: off, it keeps the full frame rate.
  - Every changed setting is kept per camera (by its name) and put back when the camera is opened again, as a USB
    camera forgets them when it loses power. "Alles zurücksetzen" returns all to the camera's defaults.
  - The driver's controls need the camera's device node to be open to apps (TV boxes such as the X96mini; not on
    phones or the Echo Show, where Android's settings remain). A small helper program (`helper/v4l2ctl.c`, static,
    built with zig per processor) reads and sets them while the camera streams. With several cameras attached, it
    takes the device node that is streaming, so it never changes another camera's settings.
- **Two cameras: picture in picture, if wanted.** With a second camera attached, "Bild im Bild" (off by default)
  shows it small in a corner (a quarter of the screen's width, framed) over the first; Left/Right or OK step through
  off and the four corners. "Kameras tauschen" swaps the big and the small picture; with the small picture off,
  "Andere Kamera" shows the other camera instead. The small one asks its camera for the smallest
  fluid size at least as wide as it is shown, so that it costs little. The big one starts first and the small one
  only after the big one's driver settings were looked up, so that each finds its own device node while only it
  streams; the settings in the menu are the big picture's camera's (swap to change the other's). Android counts
  the cameras of some drivers only at boot (the X96mini: a second USB camera appears after a restart).
- **A stalled picture** (another USB camera plugged in or out can make the camera driver stop the one on the
  screen without telling the app) is noticed after 4 s without a frame, and the camera is opened again.
- **Language:** every text on the screen is German when Android is set to German, English otherwise.

## Build and test

```sh
sh build.sh   # minimirror.apk, signed with the shared key (see ../common/apk.sh); needs zig for the helper
sh test.sh    # host tests: size and frame rate, placement, the helper's protocol and the settings' steps
```

## Notes

- On the X96mini (Android 10) the camera has a HAL1 ("legacy") driver, so camera2 runs through Android's legacy
  layer; a C920 gives 1920x1080 with the hardware MJPEG decoder; the legacy layer copies each frame once more on the GPU, which costs the app about half of one
  core. In a dim
  room the camera lowers its frame rate by itself for a longer exposure (about 24 per second at 1080p) while
  "Exposure, Auto Priority" is on.
- Two cameras on the X96mini (C920 and LifeCam HD-3000): both open at once with the HAL1 driver, the big one at
  1920x1080, the small one at 320x240; both are decoded by the one hardware MJPEG decoder. A long manual exposure
  time limits a camera's frame rate (1046, about 105 ms, gives at most 9.5 frames per second).
- Recording: the capture session takes a list of target surfaces, so a MediaRecorder's or MediaCodec's input
  surface can join the screen's without a copy.
