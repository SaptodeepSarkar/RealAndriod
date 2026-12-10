# RealAndriod

> **Reality in Android** — turn an ordinary Android phone in a Cardboard-style headset into a
> mixed-reality computer: live camera passthrough of the real world, real Android apps floating
> as resizable windows in 3D space, driven by hand tracking and head motion.

---

## What this is

RealAndriod is a **native Android XR shell**. You slide your phone into a passive (lens-only)
Cardboard headset. The app:

1. Shows the **back camera** as a live passthrough of the real world (full-screen, stereoscopic).
2. Tracks your **head rotation** (gyro) and approximates **torso movement** (ARCore / IMU).
3. Lets you **pin real Android apps** as floating, resizable windows in your view.
4. Uses **hand tracking** so your right index finger is a cursor and thumb+index is a click.
5. Provides a **palm launcher**: open your left palm (fingers fully extended, palm to camera,
   looking at it) and a watch-style list of apps appears on your palm.
6. Drops into **Theater mode** for DRM/fullscreen playback — the real app is shown on the true
   phone screen (seen through the lenses) so DRM renders perfectly, then a clap returns you to
   your restored XR scene.

It is **not** a Play Store product. It is distributed as a **sideloaded APK** (website / private
downloader). That deliberate choice unlocks `AccessibilityService` input injection, which is the
only Android mechanism that lets a 3D layer actually *click inside* third-party apps.

Reference device: **OnePlus Nord CE6** (Android 16 / OxygenOS 16, Snapdragon 7s Gen 4,
Adreno 810, 8 GB RAM, 6.78" 1.5K AMOLED). Designed to degrade gracefully on older phones.

---

## Core design decisions (locked)

| # | Decision | Choice |
|---|----------|--------|
| 1 | Distribution | **Sideload / website APK** (not Play Store) → Accessibility allowed |
| 2 | Hardware | Phone in passive Cardboard shell; back-camera passthrough |
| 3 | Rendering | **Native Kotlin + OpenGL ES** (battery-first, lowest latency) |
| 4 | Motion-to-photon budget | **< 70–80 ms** |
| 5 | Head tracking | **ARCore 6DoF** with gyro fusion; IMU 3DoF fallback |
| 6 | Panel anchoring | **World-locked SE(3) poses** (Cartesian, per-window) |
| 7 | Torso translation | ARCore if certified, IMU fallback (no faked translation) |
| 8 | Hand tracking | **MediaPipe Hand Landmarker, on-demand** (off in theater/idle) |
| 9 | Real app rendering | Freeform/VirtualDisplay capture → texture on a 3D panel |
| 10 | Real app input | **AccessibilityService gesture injection** (sideload-only) |
| 11 | DRM / fullscreen | **Theater hand-off** to the real phone screen behind the lenses |
| 12 | Scene state | In-session snapshot restored after Theater round-trip |
| 13 | Launcher | Left open palm + head-gaze → vertical watch-style list |
| 14 | Cursor / click | Right index = cursor; pinch = click; index-to-thumb-base = back |
| 15 | Grab gestures | Context-aware pinch-grab: border=resize, top bar=move, inside=scroll/click |
| 16 | Home / overview | **Clap both hands together** |
| 17 | Window chrome | Thin outline, top grab bar (move), 2-dot action button, bottom corners (resize) |
| 18 | Voice | **Skipped for MVP** |
| 19 | Visual identity | Dark glassmorphic cosmic + single vivid accent |
| 20 | Team / plan | Solo, part-time, **phased** |

---

## Documentation map

| File | Purpose |
|------|---------|
| [`README.md`](README.md) | This overview |
| [`PRD.md`](PRD.md) | Product requirements: vision, users, features, UX flows, acceptance criteria |
| [`SPEC.md`](SPEC.md) | Technical specification: architecture, rendering, tracking, capture, input, perf/battery |
| [`ANDROID_APIS.md`](ANDROID_APIS.md) | Every Android API/permission used, why, and gotchas |
| [`ROADMAP.md`](ROADMAP.md) | Phased build plan for a solo part-time developer |
| [`HANDOFF.md`](HANDOFF.md) | **Start here for implementation** — full Q&A, Kotlin setup, APIs, Phase 0 spikes |
| [`SOURCE_NOTES.md`](SOURCE_NOTES.md) | Links back to the design notes vault (`Agents Memory/RealAndriod`) |
| `docs/Workflow/App Requirement.canvas` | Existing system requirement graph (source) |
| `docs/Workflow/System Architecture.canvas` | Engine/layer architecture graph |
| `docs/Workflow/Interaction Model.canvas` | Gesture & input model graph |
| `docs/Workflow/Ui Flow.canvas` | Screen flow |
| `docs/Ui/OnBoarding.md`, `docs/Ui/Greetings.md` | Onboarding & greeting screen specs |

---

## Phase 1 onboarding prototype

The first onboarding screen is built and tested as a standalone, responsive HTML prototype:
[`docs/Ui/onboarding-phase-1.html`](docs/Ui/onboarding-phase-1.html).

```bash
npm install
npm test        # Playwright: layout, assets, contrast, touch targets, motion
npm run serve   # http://localhost:8000/onboarding-phase-1.html
```

The tests use the system Chromium at `/usr/bin/chromium` when present; set `CHROMIUM_PATH` to
override it, or run `npx playwright install chromium` on a machine without Chromium. On the
reference phone, serve the page and open it through `adb reverse`:

```bash
adb reverse tcp:8000 tcp:8000
adb shell am start -a android.intent.action.VIEW -d "http://localhost:8000/onboarding-phase-1.html"
```

---

## The one-paragraph pitch

You put your phone in a cheap Cardboard headset. Instead of a game, you see the real room
through the camera, and floating in front of you are your actual apps — Instagram, YouTube,
your notes — each in a glassy window with a glowing outline. You open your left palm and a
launcher blooms on it; you point with your right finger and pinch to tap. Walk to the couch and
the windows drift with you but don't chase your head when you look around. Start a movie and the
whole scene gracefully hands off to a crisp fullscreen view on the phone itself. Clap, and your
whole workspace is right where you left it.

---

## Status

The native XR shell is implemented in `app/`: ARCore 6DoF tracking with gyro fusion, a persistent
software world frame, world-locked windows with per-window app hosting, a package-manager app
catalogue, a palm-attached 3D launcher, and a mono-first OpenGL renderer with optional stereo and
lens distortion. Build and unit tests:

```bash
JAVA_HOME=<jdk-21> ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The reference study and module-by-module design are in
[`docs/XR_REFERENCE_ANALYSIS.md`](docs/XR_REFERENCE_ANALYSIS.md). The onboarding prototype remains
under `docs/Ui/`.
