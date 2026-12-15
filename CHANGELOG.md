# Changelog

The app keeps upstream's numbering out of the way: this fork starts at 1.0.0 and
each entry says which upstream release it was rebased on.

## Unreleased

## 1.7.4

- **Discovery follows the network** (new setting, on by default): the console search
  starts again on its own when the Wi-Fi reconnects or changes, so consoles no longer
  disappear until Wi-Fi is turned off and on, and it sends to the subnet's own
  broadcast address (for example 192.168.1.255), which also reaches the consoles
  with a VPN that leaves the local network out. Off keeps the single search on
  255.255.255.255.

## 1.7.3

- The Start + Select combo and the hidden PS button send PS to the console again
  instead of opening the stream overlay. The overlay opens with a swipe from the
  edge and, with "PS button opens the overlay" on, the PS button of a physical
  controller; with that setting off, only the swipe opens it.
- "PS button opens the overlay" is now **off by default**: out of the box every PS
  press goes to the console and the overlay opens with a swipe from the edge. If
  you turned it on yourself, it stays on.

## 1.7.2

- **Console captures** in the stream overlay (PS5): "Console screenshot" and "Save
  clip" send Create to the console. What each Create gesture does is set on the
  console (Captures › Shortcuts for Create Button) and the app cannot read it, so
  Settings has a list for each button: press, hold, press twice, or off (hidden).
  The defaults follow the console's standard shortcuts: hold for the screenshot,
  press twice for the recent gameplay (whose length is also set on the console).
  Only the overlay buttons; the controller's own Create is unchanged. Neither
  triggers the screenshot on this device.
- **Stream overlay, full screen**: the stream menu is now an overlay over the whole
  screen, with the game dimmed behind it. A header shows the console, what is
  streaming and the live bitrate and ping, next to a **Disconnect** button. Three
  columns: Console (PS, Create, Options, touchpad click, screenshot on this device),
  Display and touch screen, and Stream (bitrate, statistics, hidden PS button). It
  stays open until it is closed with ✕, B, PS or Back, and it can be walked with a
  controller: d-pad or stick to move, A to press. While it is open nothing reaches
  the console except what its buttons send.
- **PS button opens the overlay** (new setting, on by default): the PS button of a
  physical controller, the Start + Select combo and the hidden PS button open the
  overlay. The PS button of the on-screen controls still goes to the console. Its PS tile sends PS to the console: tap for the control
  center, hold for the home screen. Off sends PS straight to the console as before.
- **Statistics in three levels** from the overlay: off, compact (bitrate, ping, loss)
  and full (resolution, codec, HDR/FSR above the numbers). Ping and loss are green,
  amber or red, and the text sits on a translucent background.
- **Reconnect card**: a bitrate or HDR change, or a console still busy, shows what is
  happening with a Cancel button instead of a toast.

## 1.7.1

- **HDR switch in the stream menu** (PS5): "HDR · On/Off" reconnects the current
  stream with HDR on or off, so the difference can be compared without leaving the
  game. Only that stream changes; the HDR setting stays as it is. FSR turns off while
  HDR is on and comes back when it is off. The button can be hidden in Settings →
  "HDR switch in the stream menu" (on by default). Takes a few seconds, like a
  bitrate change.
- Console screen in landscape on phones: Connect and Options now sit right under the
  console name, and the detail pane scrolls when the screen is short, so the buttons
  are always reachable.

## 1.7.0

- **HDR** (PS5): new setting "Video and network" → HDR with Off (default), "When this
  screen supports it" and "Always (for testing)". Auto checks that the screen shows
  HDR10 and a hardware decoder handles HEVC Main10, and streams in SDR
  otherwise. The decoder is set up for 10-bit, with a fallback if it refuses; the
  colours come from the stream itself. HDR always uses H265; a PS4 never asks for it.
  The statistics overlay shows whether the picture really is HDR10 or SDR. It applies
  from the next stream. The old "H265 HDR" codec choice becomes H265 with HDR set to
  Auto.
- **FSR 1 upscaling**: new setting "Video and network" → FSR 1 upscaling (off by
  default) with its sharpening strength. The video is upscaled to the size of the view
  with AMD FidelityFX Super Resolution 1 (EASU + RCAS, MIT licence) instead of being
  stretched by the compositor. It only works when the view is larger than the stream,
  is skipped while HDR is in use, and falls back to the direct path if the GPU refuses
  it. The statistics overlay shows "FSR" while it is active. Applies from the next
  stream.
- **Touch mapping**: with the on-screen controls off, touch zones can press buttons,
  like on a Switch. Settings → Touch mapping (off by default) and an editor to draw the
  zones, choose their button and whether they react while held or on a double tap, and
  a button for a two-finger tap. Several profiles; the one in use can also be changed
  from the stream menu ("Touch map"). Touches outside the zones still reach the
  touchpad. Changes apply immediately, no new stream needed.
- **New look**: dark, console-like hybrid style across the app — one light-blue
  accent, rounded cards and pill buttons. In landscape the console screen shows the
  list on the left and the selected console on the right, with what connecting will
  use (video, codec, HDR, lost-frame mode) and Connect / Options buttons; a tap on the
  selected console also connects, and with a gamepad Start connects and Y opens its
  options. The stream menu is now a panel on the right with a close button. Portrait
  keeps the single list, where a tap connects as before.
- Fixed the console menu: Auto-connect, Edit and Delete each ran a different action
  (Edit deleted the console).
- Code review fixes:
  - Library: stopping while connecting no longer leaves the congestion-control
    thread running on freed memory; no crash or double free in the reorder queue
    when encryption starts with packets waiting; the control socket is closed once
    on cancel; a few leaks and a rare timed-wait error fixed.
  - Video decoder: recovers from a codec error instead of freezing (at most once a
    second), asks for a keyframe and sends the stream header again after a new
    surface, never counts a dropped frame as decoded.
  - App: the console screen switches between one and two panes on rotation (a
    pending auto-connect survives it); the
    touchpad tracks the second finger correctly; on-screen buttons and sticks are
    released when a system gesture takes the touch; statistics after a reconnect,
    registration log and duplicate handling, saving a manual console, settings
    import fixed.
- **Local copy of console screenshots**: Controls → "Also save console screenshots
  here" (off by default). When the Create/Share button takes a screenshot on the
  console — from any controller, the on-screen controls or touch mapping — the picture
  shown on this device is also saved as a PNG in Pictures/Chiaki. Choose whether the
  console takes screenshots on hold (default) or on press ("easy screenshots"). The
  button still reaches the console unchanged. Applies immediately.

## 1.6.2

Ported from [chiaki-ng](https://github.com/chiaki-ng/chiaki-ng) (AGPL-3.0), with thanks to its authors.

- Controller buttons and touchpad no longer get stuck: every button or touch change
  is sent in its own numbered packet, the last one is repeated a few times in case it
  was lost, and the packet header now carries the event count the console expects.
- Fixed a possible crash when a keyframe request or heartbeat is sent while the stream is
  shutting down, and a small memory leak on a failed send.
- New setting, Controls → Reliable controller events (on by default). Turning it off
  sends button and touch changes exactly as 1.6.1 did; it applies from the next stream.
- Added tests for the controller event ordering (touchpad click and finger release).

## 1.6.1

- Added an AS-IS, no-support disclaimer to the README, Settings and release notes.
- In a stream, the overlay, touch controls, statistics and hidden PS button stay clear
  of the camera cutout; the video still uses the whole screen.
- Confirming the bitrate dialog without moving the slider no longer changes the
  setting (2 Mbps became 5, anything above 100 became 100).
- Freeze mode tells the console about the frames it held back.
- The hidden PS button size can be changed from the stream overlay.
- The diagnostics counters are read consistently.
- A few missing Spanish texts.

## 1.6.0

- **Requires Android 13 or later.** Built for Android 16 (targetSdk 36).
- OpenSSL 1.1.1s, which no longer receives security fixes, replaced by 3.5 LTS.
  Oboe 1.10.0, current AndroidX, Material, Room and Kotlin.
- Fixed memory safety problems when handling malformed network data, including a heap
  overflow on frames of impossible size.
- Fixed possible crashes and hangs in registration, discovery, audio and video teardown,
  and a window leak every time the video surface went away.
- Motion sensors no longer flood the console with controller packets; buttons are never
  delayed by that limit.
- Connecting a controller no longer restarts the stream screen; buttons are released if
  it disconnects; controllers that send the dpad as keys work; stick input is delivered
  without batching.
- Auto connect gives discovery a moment before using a manually added console, so one in
  rest mode is woken first.
- Setup and settings screens no longer sit under the system bars or the keyboard, and
  Settings keeps the current page after a rotation.

## 1.5.0

- **Frame loss handling is selectable:** show, request repair (default, with backoff) or
  freeze the last good frame while repairing.
- Lost reference frames are detected from the H.264/H.265 slice headers, so a damaged
  picture is known to be damaged, and repaired, without waiting for a keyframe.
- Less self-inflicted loss: 4 MiB socket receive buffer (was 100 KiB) and a longer wait
  for a busy decoder before dropping a frame.
- Fixed: duplicated or late audio packets were reported to the console as heavy loss.
- Diagnostics overlay shows lost and repaired references and late packets.
- Fixed: audio stayed delayed after a network stall; L2/R2 sent as buttons waited for the
  next input; triggers reported on the brake/gas axes were ignored.
- PS4 streams are always H.264, and keyframes are detected correctly.
- Fixed: accents in the console keyboard, keyboard cancel, reconnect reopening in the
  background, stuck buttons, duplicated consoles on import, autoconnect running after
  leaving, motion on landscape-natural devices.
- Security: console keys no longer reach the logs or Android backups; the exported file
  is removed on the next launch.
- Low latency decoder hints, surface frame rate, Wi-Fi low latency lock, shorter audio
  buffer, session teardown off the UI thread, warning when no video arrives.
- Rumble on the controller, quality presets, experimental HDR, Spanish translation,
  reorganised settings, overlay in two rows.

## 1.4.1

- **The keyframe request is off.** It worked - the console answered 2 of 2 - but on a
  real session the repairs were suspected of feeding the problem: a keyframe is a large
  frame, asking for them repeatedly while the link is already failing can make the
  congestion it is meant to repair. The requests are gone, the counters stay, and this
  version exists to tell those two apart on the hardware.
- Everything else from 1.4.0 is untouched.

## 1.4.0

- **Keyframe on demand.** When a frame arrives with failed FEC, or whole frames are
  missing, the client asks the console for a keyframe instead of waiting for its own
  schedule. Verified on hardware: two requests, two keyframes back, the last repair
  1068 ms after the ask. Requests are capped at one every 500 ms.
- **The loss simulator now works.** It never applied: the value was stored before the
  video receiver existed, and the log announced a packet loss that was not happening.
  It applies to the running session, without reconnecting.
- **Diagnostics behind a master switch.** The simulation needs the switch on and a
  value above zero, so a slider left at 40 cannot damage a session. With it on, the
  stream overlay shows how many keyframes were asked for, how many arrived, how many
  frames failed FEC, and how long the last repair took.
- **The bitrate is a text field again,** in megabits, like everything else the user
  reads. A slider here could not refresh its own summary: the library persists the
  value and skips the redraw.
- The in-stream bitrate dialog moves to 1 Mbps steps, so a value typed by hand is no
  longer rounded up on confirmation.

## 1.3.1

Fixes found by a review of the native layer. None of them were reachable by using
the app normally, and all of them were real:

- Decoder: `set_surface()` deadlocked on a non-recursive mutex and the no-codec
  branch left it locked; the codec is now deleted while holding the lock.
- Decoder: the output thread spun a core at 100 % after a permanent codec error.
- Frame processor: off-by-one on the unit index bound, which let one packet write
  past the slot array.
- Audio: the frame callback returned holding the codec mutex; empty buffers could
  make the copy loop spin; teardown waited forever on the input buffer and joined
  without a limit.
- Stream connection: the out-of-memory path kept `state_mutex`, freezing the next
  stop.
- Settings: importing a file logged the console keys to logcat.
- Stream screen: dialogs were never tracked, because the builder's local variable
  shadowed the property and the property's type did not even match.
- Touchpad: a cancelled gesture left the pad pressed in the console.
- Session: the generation counter is now `@Volatile`.

## 1.3.0

- Settings → Diagnostics: simulate packet loss on purpose, to reproduce network
  artefacts in seconds instead of waiting for the Wi-Fi to misbehave.
- Release builds in CI, so published APKs are no longer debuggable.
- README: screenshots, the AI disclaimer and the licence of the additions.

## 1.2.1

- Touchpad tint as a ten-stop ramp with smoothstep, recomputed only when the hue
  changes.

## 1.2.0

- Invisible PS button: six positions, three visibility states, 0.6 s hold, circular
  hit test that keeps clear of the touchpad.
- Typed bindings between `preferences.xml` and `DataStore`, with a test that fails
  when the two drift apart.

## 1.1.0

- Touchpad indicator: always, only while touched, or never, with a zone tint.
- Autoconnect: skips the host list, wakes the console from rest, counts down the
  attempts.

## 1.0.0

First public build, rebased on chiaki-up 2.1.1:

- PS button from the controller with Start + Select.
- In-stream statistics: effective bitrate, loss, round trip time.
- Console keyboard, audio that survives a route change.
- Rumble strength, bitrate slider with mid-session changes, view modes.
