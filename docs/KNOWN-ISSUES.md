# Known issues

Pending work, with the reason it is still here.

## Needs verification on hardware

- The 1.6.0 platform update (targetSdk 36, OpenSSL 3.5, Oboe 1.10): registration,
  discovery, wake up, a PS4 and a PS5 session, audio, rumble, and the setup screens.
- Frame loss modes against a real console, PS4 and PS5. A PS4 may ignore the keyframe
  request; after four unanswered requests the receiver stops freezing the picture.
- Low latency decoder keys, surface frame rate, controller rumble and motion mapping
  depend on the device.
- H265 HDR is experimental and PS5 only.
- Colour: the decoder follows the stream. The detected colour standard, range and
  transfer are written to the session log (`Video output format`).

## Not implemented

- Reordering of video packets. A packet that arrives after a newer frame has started is
  dropped. The diagnostics overlay counts these (`late`); reordering adds a delay to every
  real loss, so it is only worth it if that counter grows on a real network.
- Frames lost entirely are not part of the loss figures sent to the console.
- GPU upscaling / sharpening (FSR 1). It needs an OpenGL pass between decoder and
  surface, which adds latency and has to be tuned on the device.
- Profiles per console or network. It needs a database migration and its own screen.
- Audio error concealment and microphone.
- Moving from RxJava 2 (no longer maintained) to coroutines, and from the deprecated
  system UI flags of the stream screen and the Material speed dial behaviours. They work;
  replacing them changes behaviour that has to be checked on devices.
- AGP 9 and compileSdk 37. Targeting Android 17 also needs the new local network
  permission and drops the large screen opt-out that keeps the stream in landscape.

## Allocations in the input path

`StreamInput.controllerState` builds fresh `ControllerState` copies per call and is
called from every sensor event at 250 Hz.
