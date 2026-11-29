# minimirror

The picture of the camera on the whole screen, like a mirror, on a TV box with a USB camera or on a phone (Android
7.0 and newer). Nothing else: no sound, no network, no recording (yet).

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
  camera's sizes with their frame rates, the best at the top. Up and Down move, OK chooses, Back goes up one list;
  it closes by itself after 15 s. Both settings are kept.
- **Language:** every text on the screen is German when Android is set to German, English otherwise.

## Build and test

```sh
sh build.sh   # minimirror.apk, signed with the shared key (see ../common/apk.sh)
sh test.sh    # host tests: choice of size and frame rate, placement on the screen
```

## Notes

- On the X96mini (Android 10) the camera has a HAL1 ("legacy") driver, so camera2 runs through Android's legacy
  layer; a C920 gives 1920x1080 with the hardware MJPEG decoder; the legacy layer copies each frame once more on the GPU, which costs the app about half of one
  core. In a dim
  room the camera lowers its frame rate by itself for a longer exposure (about 24 per second at 1080p).
- Recording: the capture session takes a list of target surfaces, so a MediaRecorder's or MediaCodec's input
  surface can join the screen's without a copy.
