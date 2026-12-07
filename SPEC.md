# RealAndriod — Technical Specification (SPEC)

**Version:** 0.1
**Platform:** Android (native), reference device OnePlus Nord CE6 / Android 16
**Language/stack:** Kotlin, OpenGL ES 3.x (EGL), CameraX/Camera2, MediaPipe Tasks, MediaProjection, AccessibilityService, Jetpack Compose (2D setup UI)
**Distribution:** sideloaded APK (not Play Store)

---

## 0. Guiding constraints

1. **Battery & latency first.** Every feature must justify its power cost. Hand tracking, high-res
   capture, and extra layers are opt-in/on-demand.
2. **Motion-to-photon ≤ 70–80 ms.**
3. **Sideload only**, therefore `AccessibilityService` is permitted and is the backbone of input.
4. **Graceful degradation** across devices. Reference device is midrange; older phones lose
   features (e.g., single-app capture below Android 14) but still run the core.

---

## 1. High-level architecture

```
┌──────────────────────────────────────────────────────────────────────┐
│                         RealAndriod app (Kotlin)                       │
│                                                                        │
│  ┌────────────┐   ┌─────────────┐   ┌──────────────┐   ┌───────────┐  │
│  │  Sensors    │   │  Tracking    │   │  Hand         │   │  Audio     │  │
│  │  Gyro/IMU   │──▶│  Provider    │   │  Tracking     │   │  (future)  │  │
│  │  (SensorMgr)│   │  ARCore|IMU  │   │  MediaPipe    │   │            │  │
│  └────────────┘   └──────┬──────┘   └──────┬───────┘   └───────────┘  │
│                          │ pose            │ landmarks                 │
│  ┌────────────┐   ┌──────▼──────────────────▼──────────────────────┐  │
│  │  Camera     │   │             Scene Manager                       │  │
│  │  (CameraX)  │──▶│  SpatialGraph: windows[], launcher, focus,     │  │
│  │  passthrough│   │  anchors (torso-relative), snapshot store      │  │
│  └────────────┘   └──────┬───────────────────────────┬─────────────┘  │
│                          │ scene                     │ input          │
│  ┌────────────┐   ┌──────▼─────────┐   ┌─────────────▼──────────────┐ │
│  │  Capture    │   │  Renderer       │   │  Input Router              │ │
│  │  VirtualDisp│   │  OpenGL ES      │   │  cursor/pinch/back/clap    │ │
│  │  /MediaProj │   │  stereo+timewarp│   │  hit-test → target         │ │
│  └──────┬─────┘   └──────┬─────────┘   └──────┬──────────────────────┘ │
│         │ textures        │ frames             │ injection              │
│  ┌──────▼─────────────────▼──────┐   ┌─────────▼─────────────┐        │
│  │     Panel Compositor          │   │  AccessibilityService  │        │
│  │  app texture → window quad    │   │  gesture/tap injection │        │
│  └───────────────────────────────┘   └───────────────────────┘        │
│                                                                        │
│  ┌────────────┐  ┌──────────────┐  ┌──────────────┐  ┌────────────┐   │
│  │ Launcher    │  │ Theater       │  │ MediaSession │  │ Permissions│   │
│  │ (palm)      │  │ Controller    │  │ Listener     │  │ & Onboard  │   │
│  └────────────┘  └──────────────┘  └──────────────┘  └────────────┘   │
└──────────────────────────────────────────────────────────────────────┘
```

### Modules (suggested packages)

| Module | Responsibility |
|--------|----------------|
| `camera` | CameraX binding, passthrough surface, per-eye sampling |
| `tracking` | `TrackingProvider` interface; `ArCoreTracking`, `ImuTracking`, `FusionFilter` |
| `hands` | MediaPipe Hand Landmarker, gesture classifier (pinch, open-palm, clap, index-to-thumb) |
| `render` | EGL context, GL program, stereo cameras, timewarp, lens distortion mesh |
| `scene` | Spatial graph: windows, transforms, focus, snapshot |
| `panels` | VirtualDisplay capture, texture upload, compositor |
| `input` | Cursor projection, hit-testing, gesture→action, AccessibilityInjector |
| `launcher` | Palm detection→launcher UI and app list |
| `theater` | DRM/secure/playback detection, hand-off, snapshot restore |
| `permissions` | Runtime + special permissions, settings deep-links, re-check |
| `ui2d` | Compose setup/onboarding (2D parts), settings |

---

## 2. Rendering pipeline

### 2.1 Passthrough
- CameraX **Preview** into a `SurfaceTexture` → external OES texture.
- Render the camera texture as a **background full-screen quad** per eye.
- Because the camera has a limited FOV, the passthrough is **cropped/scaled** to the headset's
  effective FOV; expose a settings slider for FOV/scale to reduce "tunnel vision".
- Optional: slight **edge vignette** to blend the camera edge into black (comfort).

### 2.2 Stereo
- Two virtual cameras separated by **IPD** (default ~63 mm; adjustable).
- One framebuffer with two viewports (left = left half of screen, right = right half), or two
  passes. Physically the phone screen is split into the two eye images by the cardboard lenses.
- **Lens distortion correction** via a pre-warp mesh (barrel distortion) tuned per lens/profile.
  Ship a few presets (Cardboard v1/v2/generic) + user calibration later.
- **Asynchronous timewarp (ATW)**: on each frame, re-project the last rendered image using the
  freshest sensor orientation to hide tracking latency. This is critical to hit the latency budget.

### 2.3 Panels
- Each window = a textured quad in 3D space.
- Panel texture = the captured app's surface (see §3).
- Chrome (outline, top bar, action button, corners) drawn as vector/GL geometry around the quad,
  billboarded to face the camera.
- Depth: panels have an assigned z; overlapping uses depth or explicit draw order + focus.

### 2.4 Frame loop (target)
```
sensor sample (latest) → FusionFilter.pose
camera frame (latest OES texture)
hand landmarks (latest, throttled)
for each eye: build view/proj from pose+IPD → draw passthrough bg → draw panels → draw chrome/launcher/cursor
submit → swap
ATW re-project before scan-out
```

---

## 3. Real-app capture (the core technical risk)

Android cannot reparent another app's UI into your own GL view. Two viable strategies, both
must be **spiked early** (see ROADMAP Phase 0):

### 3.1 Strategy A — VirtualDisplay + freeform (preferred if it works)
- Create a `VirtualDisplay` owned by the app with a `SurfaceTexture`/`ImageReader` surface.
- Launch target apps onto it with `ActivityOptions.setLaunchDisplayId(displayId)` +
  `setLaunchWindowingMode(WINDOWING_MODE_FREEFORM)`.
- Render the virtual display's surface as the panel texture.
- **Risk:** requires `FEATURE_FREEFORM_WINDOW_MANAGEMENT`; OnePlus/Oppo generally do **not**
  expose freeform. Public virtual displays may also be restricted. → **Verify first.**

### 3.2 Strategy B — Single-app screen capture (Android 14+)
- Use the Android 14+ **single-app screen sharing** flow (`MediaProjection` with per-app choice)
  to capture one chosen app while your app is foreground.
- That app keeps running; its content is mirrored to your capture surface → panel texture.
- Input still routed via Accessibility (§4).
- **Risk:** behavior of the captured app while backgrounded varies; DRM renders black.

### 3.3 DRM / secure surfaces
- If the captured surface is `FLAG_SECURE` (e.g., Netflix video), the texture is **black**.
- Detect via: MediaSession state (playing), and/or user pressing Fullscreen.
- → Enter **Theater hand-off** (§5), which shows the **real app on the real display**, so DRM
  renders natively (nothing captured).

### 3.4 Failure fallback
- If neither A nor B works on a given device, panels fall back to a **view-only snapshot** or the
  app opens in **true fullscreen 2D** (still useful, just not floating). Communicate clearly.

---

## 4. Input system

### 4.1 Hands → semantics (MediaPipe)
Landmarks (21 per hand) → classifiers:
- **Index cursor:** right index fingertip (landmark 8) → unproject a ray into the scene → hit-test
  against panel planes / launcher list → cursor position (clip to focused surface).
- **Pinch:** distance(thumb tip 4, index tip 8) below threshold for N ms, with hysteresis.
- **Click:** a pinch down+up cycle under a movement threshold and short duration.
- **Back:** index tip travels down toward the base of the thumb (landmark 2 / thenar) with a
  recognizable downward trajectory → Back event on focused screen.
- **Pinch-grab:** pinch held while moving → a drag with a *target role* determined at pinch start:
  - hit **border strip** → resize (grab nearest corner/edge)
  - hit **top grab bar** → move
  - hit **content area** → scroll (or click if quick release)
- **Open palm:** all 5 fingers extended (finger-extension classifier), palm normal facing camera,
  whole hand in frame.
- **Clap:** both palms detected, distance between palm centers collapses below threshold within a
  short window → Home/overview.
- **Head-gaze at palm:** head forward vector intersects the palm region (approx of eye gaze).

### 4.2 Injection into real apps
- `AccessibilityService`:
  - **Tap/click**: either `AccessibilityNodeInfo.performAction(ACTION_CLICK)` on the node under
    the cursor, or `dispatchGesture(GestureDescription)` with a tap at the mapped point.
  - **Dispatch to captured/other display**: use `GestureDescription.Builder.setDisplayId()`
    (API 30+) where applicable; otherwise map to the app's window coordinates on the default
    display.
  - **Scroll**: `dispatchGesture` with a swipe stroke.
  - **Back/Home**: perform `GLOBAL_ACTION_BACK` / `GLOBAL_ACTION_HOME` on the service.
- **Coordinate mapping**: screen→panel UV→app-window pixel space; keep a transform per window.

### 4.3 Event flow
```
MediaPipe landmarks ─┐
gyro pose ───────────┼─▶ GestureEngine ─▶ SemanticEvent{Click,Back,Scroll,Move,Resize,Home,Open}
camera/window rects ─┘                       │
                                             ▼
                                   SceneManager / InputInjector
```

---

## 5. Theater mode

```
Trigger: Fullscreen action  OR  MediaSession playing  OR  FLAG_SECURE detected
  1. Snapshot SceneManager → Snapshot{ windows:[appId, transform, size, z, focus] } (in memory)
  2. Tear down / pause XR render loop (save power)
  3. Bring the real app to true fullscreen on the DEFAULT display
     (startActivity/launch intent; hide our overlay; we are backgrounded)
  4. User watches through lenses; DRM renders natively (no capture)
Exit: clap gesture (via Accessibility global gesture) OR our overlay Home affordance
  5. Restore Snapshot → rebuild windows at saved transforms
  6. Resume XR render loop + hand tracking
```

- **Detection of playback**: `MediaSessionManager` + `NotificationListenerService` to see active
  sessions and `PlaybackState.STATE_PLAYING`.
- **Getting back from true fullscreen** while our app is backgrounded requires the Accessibility
  service (clap gesture) to launch us again / send back. Design the return path carefully.

---

## 6. Tracking

### 6.1 Interface
```kotlin
interface TrackingProvider {
  fun start()
  fun stop()
  fun latestPose(): Pose   // rotation quaternion + translation (torso), timestamp
}
```

### 6.2 Implementation
- **ImuTracking:** `SensorManager` gyro + accelerometer (+ magnetometer) → orientation via
  sensor fusion (complementary/Madgwick or `RotationVector` sensor). Translation estimated by
  double-integrating acceleration with heavy smoothing + step detection; **drift corrected by
  gentle re-centering** (blend toward zero over time or on explicit Recenter).
- **ArCoreTracking:** where `ArCoreApk.checkAvailability()` == supported, use ARCore pose
  (6DoF, camera-based) and map to torso frame.
- **FusionFilter:** fuses both; prefers ARCore translation, always uses gyro rotation for lowest
  latency; output is **torso pose** used to anchor panels.

### 6.3 Anchoring rule (critical)
- Panels are stored in a **torso-relative** coordinate frame.
- Head rotation is applied **only to the view camera**, never to panel transforms.
- Torso translation is applied to the panel frame → panels "walk with you" but don't chase head.

---

## 7. Palm launcher

- Runs only when `hands` detects the **open-palm summon condition** (F-25) and head-gaze hits palm.
- Anchored to the left palm position (from landmarks) or, if unstable, a stable point in front of
  the torso at palm height.
- Renders a **vertical watch-style list**: `[icon][name]` rows, current item highlighted.
- Right index cursor navigates; pinch opens.
- Dismiss on: palm close, look-away, item opened, clap.
- Show **all installed launchable apps + recents** (query `PackageManager` `queryIntentActivities`
  for `ACTION_MAIN`/`CATEGORY_LAUNCHER`).
- Battery: launcher forces hand tracking on while visible; off otherwise.

---

## 8. Permissions & onboarding

| Permission | When | Required? | Notes |
|-----------|------|-----------|-------|
| `CAMERA` | Launch | **Yes (blocking)** | passthrough + hands |
| `RECORD_AUDIO` | future voice | No | not in MVP |
| `SYSTEM_ALERT_WINDOW` | Setup | Yes for overlay | "Display over other apps" |
| `BIND_NOTIFICATION_LISTENER_SERVICE` (special) | Setup | Yes for MediaSession | for theater detection |
| `BIND_ACCESSIBILITY_SERVICE` (special) | Setup | **Yes for input injection** | sideload; user enables manually |
| `FOREGROUND_SERVICE` (+ camera/mic types) | Runtime | Yes | keep capture alive |
| `POST_NOTIFICATIONS` (13+) | Setup | Recommended | status |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Setup | Recommended | keep tracking alive |
| `PACKAGE_USAGE_STATS` (optional) | Setup | Optional | recents/focus heuristics |

- Onboarding P3 lists each permission, deep-links to the exact settings page, and re-checks on
  return. **No dead ends.**
- Explain *why* Accessibility is needed (cursor click injection) clearly, since it is sensitive.

---

## 9. Data model

```kotlin
data class Panel(
  val id: String,
  val packageName: String,
  val label: String,
  val transform: Transform,   // torso-relative position, rotation, scale (size)
  val z: Int,                  // stacking
  val displayId: Int?,         // virtual/single-app capture target
  val secure: Boolean
)

data class Transform(val x: Float, val y: Float, val z: Float, val yaw: Float, val pitch: Float, val roll: Float, val widthM: Float, val heightM: Float)

data class SceneSnapshot(val panels: List<Panel>, val focusedId: String?)
```

Stored in memory (in-session). Settings via `DataStore`.

---

## 10. Performance & battery

- **Frame budget** at 72–90 Hz: render ≤ 11 ms; ATW hides tracking latency.
- **Latency budget** (target ≤ 80 ms):
  - camera exposure/readout ~16–33 ms
  - sensor→pose < 5 ms
  - render ~11 ms
  - display scan-out ~8–16 ms
- **Adaptive quality:** drop panel capture resolution, hand-tracking FPS, and passthrough res when
  thermal/battery pressure rises (use `PowerManager` thermal status + frame timing).
- **Hand tracking:** downscale input (e.g., 320–480 px), 15–30 Hz, paused in Theater, idle timeout.
- **Capture:** capture at the window's pixel size, not full screen.
- **Foreground service** with `camera` type; stop render when app backgrounded.
- Instrument: GPU frame time (`GPU Profiler` / `FrameMetrics`), power via `BatteryManager`.

---

## 11. Build & distribution

- Gradle (Kotlin DSL), `compileSdk 36`, `targetSdk 36`, `minSdk 31` (degrade features below 34/36).
- Native libs: MediaPipe Tasks (`com.google.mediapipe:tasks-vision`), ARCore (optional module).
- OpenGL ES 3.0 baseline (widely supported); fall back GLES 2 if needed.
- Signed APK distributed via website/private downloader. Include an in-app updater note (no Play).
- Safe defaults: no telemetry; camera/mic only on-device.

---

## 12. Feasibility spikes (do before building UI)

1. **VirtualDisplay app launch** on the Nord CE6 (Strategy A) — does freeform/display launch work?
2. **Single-app capture** on Android 16 (Strategy B) — does a captured app keep updating?
3. **Accessibility injection** into a captured/background app — latency + correctness.
4. **Stereo passthrough latency** — measure motion-to-photon at 72/90 Hz with ATW.
5. **Hand tracking throughput** — MediaPipe at target res/FPS on Adreno 810; measure heat/drain.
6. **MediaSession detection** of playback for Theater trigger.

If 1 fails and 2 is viable → commit to Strategy B + Accessibility. If both fail on the target
device → the "floating real apps" promise is at risk on that hardware; consider a device
qualification list.
