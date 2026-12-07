# RealAndriod — Android APIs & Permissions

Every platform API this project depends on, why it's needed, and the gotchas that bite.
Reference device: OnePlus Nord CE6 / Android 16.

> **Distribution note:** RealAndriod is **sideloaded**, not shipped on Play Store. That is what
> makes `AccessibilityService` usable for input injection. On Play this would be a policy
> violation; here it is legitimate.

---

## 1. Camera / passthrough

| API | Use | Notes |
|-----|-----|-------|
| **CameraX** `Preview` / `Camera2` `CameraDevice` | Back-camera live passthrough | CameraX for simplicity; drop to Camera2 if you need raw control over 60/90 fps + low latency. |
| `SurfaceTexture` (external OES) | Feed camera frames into GL | Render as screen-space background quad. |
| `ImageAnalysis` (CameraX) | Hand tracking frames | Downscale — do **not** feed full-res to MediaPipe. |
| `CameraCharacteristics` | Pick widest back lens | Nord CE6 main is 76° FoV; wide-ish but not great for passthrough; consider the 2MP aux is useless. |

**Permissions:** `CAMERA` (runtime, blocking).

**Gotchas**
- Camera FOV ≪ headset FOV → tunnel vision. Crop/scale + vignette.
- Low light = noisy passthrough. No night mode in realtime.
- Camera and hand analysis share bandwidth; use separate `UseCase` with reduced analysis res.
- Screen-off/thermal can degrade camera FPS; monitor.

---

## 2. Sensors & tracking

| API | Use |
|-----|-----|
| `SensorManager` + `Sensor.TYPE_GAME_ROTATION_VECTOR` / `TYPE_ROTATION_VECTOR` | 3DoF head rotation (low latency) |
| `Sensor.TYPE_LINEAR_ACCELERATION` / `TYPE_ACCELEROMETER` | Torso translation estimate (IMU fallback) |
| `Sensor.TYPE_GYROSCOPE` | Angular velocity for ATW / fusion |
| **ARCore** (`com.google.ar:core`) | 6DoF pose where device certified (optional module) |
| `ArCoreApk.checkAvailability()` | Feature-detect ARCore before use |

**Permissions:** none (sensors are free). ARCore adds camera (already have).

**Gotchas**
- OnePlus Nord CE6 is **likely not ARCore-certified** → assume IMU path is the real one on the
  reference device. Verify with `checkAvailability`.
- `ROTATION_VECTOR` includes magnetometer (can lag/jump near metal); `GAME_ROTATION_VECTOR`
  excludes it — better for VR rotation.
- IMU translation **drifts**; cannot alone give true world position. Use smoothing + re-center.
- Use `SensorEvent.timestamp` (nanoseconds) for latency alignment, not wall clock.

---

## 3. Rendering

| API | Use |
|-----|-----|
| **OpenGL ES 3.x** + `EGL14` | Stereo renderer, shaders, textures |
| `SurfaceView` / `TextureView` | GL surface host |
| `Choreographer` / `FrameMetrics` | Frame pacing & timing |
| **Filament** (optional) | If you prefer PBR over hand-rolled GL |

**Gotchas**
- Render two viewports (left/right eye); apply lens distortion mesh.
- Use **asynchronous timewarp** to hide sensor→display latency.
- Prefer `GLSurfaceView` with continuous rendering in a dedicated thread; avoid UI-thread GL.
- Watch thermal throttling — the Adreno 810 will downclock in long sessions.

---

## 4. Real-app capture

| API | Use | Notes |
|-----|-----|-------|
| `DisplayManager.createVirtualDisplay()` | Render an app onto a private display | Flags: `VIRTUAL_DISPLAY_FLAG_PUBLIC` may be needed to host other apps; verify permissions. |
| `ActivityOptions.setLaunchDisplayId()` | Launch an app onto the virtual display | Needs display to accept activities; OEM-dependent. |
| `ActivityOptions.setLaunchWindowingMode(WINDOWING_MODE_FREEFORM)` | Freeform window | Requires `FEATURE_FREEFORM_WINDOW_MANAGEMENT` — **usually absent on OnePlus**. |
| `MediaProjection` + `MediaProjectionConfig.createConfigForUserChoice()` | **Android 14+ single-app capture** | Fallback strategy; captures one chosen app. |
| `ImageReader` / `SurfaceTexture` | Receive captured frames | Feed into panel texture. |
| `PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT` | Feature-detect | Gate Strategy A on this. |

**Permissions:** `MediaProjection` consent dialog (runtime), `FOREGROUND_SERVICE` +
`FOREGROUND_SERVICE_MEDIA_PROJECTION` (Android 14+).

**Gotchas**
- **DRM/`FLAG_SECURE` surfaces capture as black** — by design. → Theater hand-off.
- Launching *other apps'* activities onto your display is restricted by OEM; spike it.
- Android 14+ single-app capture is the most likely-to-work path on stock OnePlus.
- Capture at window pixel size, not full screen (perf + battery).

---

## 5. Input injection (sideload only)

| API | Use | Notes |
|-----|-----|-------|
| **`AccessibilityService`** | Inject taps, swipes, back/home | The only way to click into third-party apps. |
| `AccessibilityService.dispatchGesture(GestureDescription, ...)` | Synthesize touch gestures | Tap = short path; scroll = swipe. |
| `GestureDescription.Builder.setDisplayId()` (API 30+) | Aim gestures at a specific display | For virtual-display-hosted apps. |
| `AccessibilityNodeInfo.performAction(ACTION_CLICK / ACTION_SCROLL_*)` | Act on nodes directly | More reliable than blind coordinates when nodes exist. |
| `performGlobalAction(GLOBAL_ACTION_BACK / GLOBAL_ACTION_HOME)` | Back / Home | Map to index-to-thumb-base / clap. |
| `SYSTEM_ALERT_WINDOW` | Draw overlay chrome outside our activity | For the window border/action button when needed. |

**Configuration:** `accessibility_service_config.xml` with `canPerformGestures="true"`,
`canRetrieveWindowContent="true"`, appropriate `accessibilityEventTypes`.

**Gotchas**
- User must **manually enable** the service in Settings (deep-link them, re-check on return).
- Use `dispatchGesture` for coordinates; `performAction` when the node is known (more robust).
- Batch/minimize injections; each has latency. Keep the tap path short.
- Coordinates must be transformed from panel UV → app window pixels per window.

---

## 6. Playback / Theater detection

| API | Use |
|-----|-----|
| **`NotificationListenerService`** | Access active `MediaSession`s |
| **`MediaSessionManager.getActiveSessions()`** | Read `PlaybackState` (is it PLAYING?) |
| `PlaybackState.STATE_PLAYING` | Trigger Theater hand-off |
| `ActivityOptions` / launcher `Intent` | Bring real app to true fullscreen for theater |
| `WindowManager.LayoutParams.FLAG_SECURE` (detect via capture black / metadata) | Secure surface heuristic |

**Permissions:** `BIND_NOTIFICATION_LISTENER_SERVICE` (special access; user enables in Settings).

**Gotchas**
- `MediaSessionManager.getActiveSessions` needs notification-listener access.
- Detecting "playback started" is heuristic; also expose a manual Fullscreen button (§chrome).
- Returning from true fullscreen requires relaunching RealAndriod → use Accessibility/overlay.

---

## 7. Hand tracking

| API / library | Use |
|-----|-----|
| **MediaPipe Tasks Vision — Hand Landmarker** (`com.google.mediapipe:tasks-vision`) | 21 landmarks × 2 hands |
| GPU delegate | Run on Adreno 810 GPU |
| `ImageAnalysis` frames (downscaled) | Input to landmarker |

**Gotchas**
- Run **on demand**: reduced resolution (≤480 px), 15–30 Hz, paused in Theater/idle.
- Two-hand tracking costs more; enable only when needed (launcher/clap).
- Model bundle (~few MB) ships in assets or downloads once.
- Coordinate mapping: image → camera → world → panel.

---

## 8. App listing / launch

| API | Use |
|-----|-----|
| `PackageManager.queryIntentActivities(ACTION_MAIN, CATEGORY_LAUNCHER)` | Enumerate launchable apps for the palm launcher |
| `PackageManager.getLaunchIntentForPackage()` | Launch an app |
| `UsageStatsManager` (optional) | Recents / most-used ordering |

**Permissions:** `QUERY_ALL_PACKAGES` (Android 11+ package visibility) or a `<queries>` manifest
declaration; `PACKAGE_USAGE_STATS` (special) only if you want usage-based recents.

---

## 9. Lifecycle, background, power

| API | Use |
|-----|-----|
| `ForegroundService` (`camera` type) | Keep passthrough/capture alive |
| `PowerManager` / `PowerManager.getCurrentThermalStatus()` | Adaptive quality on heat |
| `BatteryManager` | Battery-aware throttling |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Avoid doze killing tracking |
| `WindowManager` / `DisplayManager` | Real display metrics, refresh rate (`Display.getSupportedModes()`) |
| `Vibrator` / `VibratorManager` | Haptic feedback on click/select |
| `SoundPool` / `AudioAttributes` | UI sounds, spatial audio (future) |

---

## 10. 2D setup UI (Compose)

| API | Use |
|-----|-----|
| Jetpack Compose | Onboarding, permission screens, settings |
| `ActivityResultContracts.RequestPermission` | Runtime permissions |
| `Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS / ACTION_MANAGE_OVERLAY_PERMISSION / ACTION_NOTIFICATION_LISTENER_SETTINGS)` | Deep-link special permissions |
| `Lifecycle` / `onResume` | Re-check permissions after returning |

---

## 11. Permission summary table

| Permission | Type | MVP required | Purpose |
|-----------|------|--------------|---------|
| `CAMERA` | Runtime | **Yes** | Passthrough, hands, tracking |
| `RECORD_AUDIO` | Runtime | No | Future voice |
| `SYSTEM_ALERT_WINDOW` | Special | Yes | Overlay chrome / return path |
| Notification listener | Special | Yes | MediaSession → Theater trigger |
| Accessibility service | Special | **Yes** | Input injection into real apps |
| `FOREGROUND_SERVICE` (+camera/mic types) | Manifest | Yes | Keep alive |
| `POST_NOTIFICATIONS` | Runtime (13+) | Recommended | Status/foreground notif |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Special | Recommended | Stability |
| `QUERY_ALL_PACKAGES` / `<queries>` | Manifest | Yes | App list |
| `PACKAGE_USAGE_STATS` | Special | Optional | Recents ordering |

---

## 12. Minimum / target SDK guidance

- `minSdk 31` (Android 12): core passthrough + tracking + own panels.
- Single-app capture requires **Android 14 (API 34)** → best experience on 14+.
- `targetSdk 36` (Android 16) for the reference device.
- Feature-detect everything (`FEATURE_FREEFORM_WINDOW_MANAGEMENT`, ARCore, API level) and degrade.
