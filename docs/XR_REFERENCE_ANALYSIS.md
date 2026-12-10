# XR Reference Analysis and Target Architecture

Status: analysis for the tracking / windowing / launcher pass. Written after reading the source of
all four reference projects, and after auditing the current `app/src/main/java/com/realandriod/app/xr`
code. Line references point at this repository unless stated otherwise.

---

## 1. What each reference actually is

| Project | License | Stack | What it proves |
|---|---|---|---|
| Safeer1877/PhoneXR | Apache-2.0 | Kotlin + C++/JNI, **Vulkan 1.1**, ARCore 1.44, MediaPipe, LiteRT, minSdk 26, compileSdk 36 | A phone can run a 120 Hz stereo VR loop with ARCore tracking, GPU hand mesh and late-stage reprojection |
| brenpoly/CardboardXR | Apache-2.0 | Unity 6000.6.8f1, URP, AR Foundation, C#, Android + iOS | The most complete phone-VR reference: Cardboard optics math, distortion mesh, 400 Hz gyro fusion with 30 Hz ARCore correction, palm decoding |
| pocket-xr/pocket-xr | **GPL-3.0** | Kotlin + Compose, native Monado AAR, ALVR, Moonlight, AIDL panel hosting | Production spatial window management: per-window VirtualDisplay, layout persistence, 3D launcher, focus and task routing |
| monado/monado | BSL-1.0 | C/C++, OpenXR runtime, Vulkan/GL | Compositor architecture: device → space relation → layers → distortion → display, with prediction and timewarp |

Licensing consequence: PhoneXR, CardboardXR and Monado are permissive and their **algorithms** can
be reimplemented with attribution. Pocket XR is GPL-3.0; it is used here **only as an architectural
reference**, and no Pocket XR source is copied or adapted.

---

## 2. PhoneXR (Apache-2.0)

### Structure

```
app/src/main/kotlin/com/phonexr/
  PhoneXRService.kt            foreground service, owns runtime
  home/HomeActivity.kt         SurfaceView + render thread
  runtime/tracking/
    ARCoreTracker.kt           ARCore session, headless EGL, thermal guard
    SensorFusion.kt            3DoF fallback
    HandTracker.kt             MediaPipe LIVE_STREAM
    TrackingListener.kt        direct callbacks, deliberately not Flow
  runtime/rendering/StereoRenderer.kt   SurfaceHolder → dedicated render thread → JNI
  sdk/CardboardSDK.kt          JNI: Cardboard head tracker + lens params (sdk/ module)
app/src/main/cpp/
  vulkan_stereo.cpp            swapchain, eye image, pipelines, LSR push constants
  shaders/post.frag            reprojection + barrel distortion + chromatic aberration
  shaders/panel.vert           instanced panels (hardcoded 12-panel circle)
```

### Tracking

- `Session(context, EnumSet.of(Session.Feature.SHARED_CAMERA))`, headless EGL context (1x1
  pbuffer) on `HandlerThread("arcore-thread")` at `THREAD_PRIORITY_URGENT_DISPLAY`.
- `setCameraTextureName()` once, `setDisplayGeometry()` hardcoded to `ROTATION_90, 2400, 1080`
  (a defect), then `resume()`.
- Creates one `Anchor` at the first valid `displayOrientedPose`; publishes poses as
  `anchor.pose.inverse().compose(cameraPose)` (anchor-local). Y is negated for Vulkan.
- Velocity EMA `alpha = 0.7`, passes velocity + world acceleration + timestamp to native.
- Thermal: `PowerManager.getThermalHeadroom()` every 5 s; pauses the session below 0.15.
- `SensorFusion` integrates gyro and then *patches* quaternion components with
  `qx += scale * ay; qy -= scale * ax` — not a correct tilt correction, do not copy.

### Rendering

- Both eyes rendered into one swapchain image, left `[0, halfWidth)`, right `[halfWidth, width)`.
- IPD `kIPD = 0.063f` metres, applied by translating the eye view matrix ±IPD/2.
- `post.frag` performs, per eye: SBS viewport split → convergence shift → late-stage reprojection
  with a 3x3 homography → radial barrel distortion `1 + k1 r² + k2 r⁴` → chromatic aberration
  (separate UV scale for R and B) → black outside the lens.
- `OneEuroFilter(120 Hz, mincutoff = 1.0, beta = 0.007, dcutoff = 1.0)` for hand joints.
- `panel.vert` places 12 panels on a 1.2 m circle with a breathing animation — panels are
  generated in the shader, **not** world-anchored objects. Not a model for our window system.

### Reusable ideas

1. A single render thread, priority boost, no per-frame logging.
2. Late-stage reprojection on the final full-screen pass (we implement it as an optional pass).
3. Barrel + chromatic aberration in one post shader.
4. Thermal headroom polling with hysteresis.

### Do not reuse

- The hardcoded display geometry, the shader-generated panel layout, the component-patching IMU
  filter, or the ARCore-anchor-as-world-origin trick (except as inspiration: an anchor is a
  reasonable software origin, but the origin must be managed by `SpatialWorld`).

---

## 3. CardboardXR (Apache-2.0) — the most relevant tracking reference

### Structure

```
Assets/_Project/Scripts/
  Stereo/
    StereoRig.cs                mono / stereo rigs, eye cameras, compositor, mesh warp
    LensDistortion.cs           FOV, viewports, projection, distortion mesh (Cardboard SDK port)
    PolynomialRadialDistortion.cs  p' = p(1 + K1 r² + K2 r⁴), secant-method inverse
    ViewerParams.cs             Cardboard device params (lens distance, FOV, K coefficients)
    ScreenMetrics.cs            physical screen size from xdpi/ydpi, landscape swap
    ArPoseSource.cs             timestamped ARCore camera poses
    HeadPoseFusion.cs           6DoF fusion: gyro rotation + ARCore position
    GyroHeadTracker.cs          400 Hz sensor fusion, bias learning, prediction
    AnchorPlacer.cs             ARCore anchors in session space under one XR Origin
  Hands/
    PalmDecoder.cs              BlazePalm SSD anchors (2016 anchors, 18 values)
    PalmGesture.cs, PinchDetector.cs, OneEuroFilter.cs
```

### Optics math (worth reproducing exactly)

`ViewerParams.CardboardV1`: `screenToLensDistance = 0.042 m`, `interLensDistance = 0.06 m`,
`leftEyeFieldOfViewAngles = {40, 40, 40, 40}°`, `trayToLensDistance = 0.035 m`,
`distortionCoefficients = {0.441, 0.156}`.

- Eye offset in head space: `(±interLensDistance/2, 0, 0)`.
- Per-eye asymmetric frustum from the four FOV angles.
- Screen UV (whole landscape screen, origin bottom-left) → tan-angle:
  `t = (u * viewportWidth - eyeOffsetX, v * viewportHeight - eyeOffsetY)`.
- Distortion: `p' = p * (1 + K1 r² + K2 r⁴)`, `r² = |p|²` in tan-angle units.
- Undistort by secant iteration on the radius, max 100 iterations, tolerance 1e-4.
- A 40×40 grid mesh warps each eye texture onto its half of the screen; vertices are already in
  NDC, UVs index the eye texture.

We use the same polynomial and the same secant inverse, but as a fragment-shader warp over a
full-screen triangle rather than a mesh, because one pass is cheaper than a 40×40 mesh per eye.

### 6DoF fusion (the important part)

`HeadPoseFusion` runs two modes:

- **3DoF**: `GyroHeadTracker` rotation only, display up to 120 Hz, ARCore off.
- **6DoF**: rotation still comes from the gyro at ~400 Hz. ARCore's ~30 Hz poses (45–100 ms old on
  arrival) are used for (a) position and (b) a slow yaw-only alignment. An accelerometer
  integrator produces position between fixes, and the result is predicted forward to display time.
- `kTrackingTimeoutNs = 300 ms`: no ARCore pose for this long = tracking lost.
- A fix is rejected when it is inconsistent with the heading-corrected pose; after 10 rejections
  the position filter re-anchors at rest instead of jumping. Three mismatched rotation pairs in a
  row stop acceleration integration ("coast").
- `k_MaxSpeed = 3 m/s`: a position estimate faster than this has run away → re-anchor.
- The camera is not between the eyes: `m_CameraToEyes = (0.062, -0.02, -0.066) m` in head axes,
  eased in over 0.5 s, so the view continues from where it was when ARCore starts or relocalizes.
- `ArPoseSource` stamps every pose with the camera image capture timestamp, so latency is
  measurable; it also reports min/max age.

### Reusable ideas

1. **Never let ARCore rotation drive the view directly.** Gyro fills in at 200–400 Hz; ARCore
   corrects position and slowly corrects heading.
2. Timestamped pose history and prediction to display present time; clamp the prediction.
3. Reject implausible fixes instead of accepting a jump.
4. Camera-to-eye offset for passthrough.
5. `OneEuroFilter` (minCutoff/beta) for hand and palm data.
6. Mono mode is a first-class presentation mode: one camera, ordinary perspective, no distortion.
   This matches our lens-less headset exactly.

### Do not reuse

- Unity components, AR Foundation, `MonoBehaviour` lifecycle, or any C# directly.

---

## 4. Pocket XR (GPL-3.0) — architecture reference only

### Structure (relevant parts)

```
core/src/main/kotlin/com/hayeco/flipspaces/core/spatial/
  SpacePanel.kt            window model: app, yaw/pitch/distance, width/height degrees, curve
  AllWindows.kt            group transforms with limits
  ArrangeLayouts.kt        preset layouts
  LayoutsFile.kt           cross-platform JSON layout format v1
  NewWindowSize.kt         default size/distance, sliders
  HeadFusion.kt            axis maps, fusion settings
  HeadPrediction.kt        ImuClock + pose at display present time
  GyroRing.kt, HeadPoseHistory.kt, HeadPosition.kt
  FocusedWindow.kt         focus persistence across Space starts
  LaunchDisplay.kt         task routing when an app opens on the wrong display
app/src/main/kotlin/com/hayeco/flipspaces/spatial/
  SpaceStore.kt            persisted layout + optics
  PanelHost.kt             per-window VirtualDisplay/MediaProjection hosting (AIDL)
  SpaceRenderer.kt         OpenGL/EGL renderer, panel textures
  LauncherGl.kt            3D launcher drawn in the scene
  SpaceSession.kt, SpaceActivity.kt
```

### Window model

Windows are stored **angularly**: `(yawDeg, pitchDeg, distanceM, widthDeg, heightDeg, curve)`.
That is a spherical, user-centred layout, not a room-fixed Cartesian one: the whole arrangement
rotates with the user's recentered frame. Group operations multiply distance and angular size so
the arrangement keeps its shape (`AllWindows`), with per-window limits clamped as a group.

For RealAndriod we deliberately choose **Cartesian SE(3) poses** instead, because the requirement
is that a pinned window stays at a fixed physical place while the head moves and while the user
walks; a spherical layout is anchored to the user, not to the room.

### Persistence

`LayoutsFile` is a versioned JSON document (`format: "pocket-xr-layouts"`, `version: 1`) holding
named presets of windows with app identifiers per platform (`android` package, `deck` id) and the
angular parameters. `SpaceStore` persists settings and layout through SharedPreferences. This
confirms the design of our `LayoutStore`: versioned JSON, app package + pose + size per window,
DataStore instead of SharedPreferences.

### Launcher and focus

- `LauncherGl` draws the launcher inside the 3D scene rather than as a 2D overlay.
- `LauncherAtStart`, `LauncherIconShape`, `ControlCenter` show a launcher with icon shapes,
  categories and a watch-style column.
- `FocusedWindow` keeps focus across renderer restarts and restores it only if the same app still
  occupies the same window id.

### Task routing

`LaunchDisplay` is a catalogue of Android task pitfalls: an app can start a screen on the phone's
display instead of its window display, because the start came from a service, a PendingIntent or a
trampoline activity. Pocket XR watches for a new task of the window's app on display 0 within 20 s
of a press and moves it back with `am display move-stack`. We do not need this yet, but the
`AndroidAppBridge` should log `ActivityOptions`/task creation so this remains possible.

### Head prediction

`ImuClock` maps device timestamps to host timestamps with a minimum-latency offset and 100 ns per
sample drift correction; `HeadPrediction` evaluates the fused pose at the display's present time.
Both ideas are directly applicable and are implemented in `TrackingService`/`StereoRenderer`.

---

## 5. Monado (BSL-1.0) — compositor architecture

Relevant tree:

```
src/xrt/compositor/
  main/comp_compositor.c      frame pacing, session state, layer submission
  main/comp_renderer.c        per-frame rendering: layers, projection, distortion
  main/comp_target_swapchain.c swapchain/present timing
  main/comp_window_android.c  Android surface acquisition
  multi/                      multi-device compositor
src/xrt/auxiliary/math/
  m_imu_3dof.c                gyro/accel complementary fusion
  m_predict.c                 pose prediction: rotate angular velocity into body space,
                              integrate quaternion by delta time, no angular acceleration
  m_filter_one_euro.c         One Euro filter (fc_min, beta, derivative cutoff)
  m_optics.c / m_matrix_projection.cpp   FOV, projection, distortion helpers
  m_relation_history.cpp      pose history for timewarp
```

Architecture takeaway: a compositor is three separable stages — (1) pose prediction and history,
(2) layer composition into eye images, (3) distortion + display driving. Monado keeps those in
different modules and lets the distortion type vary per device (none, mesh, polynomial, Vive).

We mirror that separation in `StereoRenderer`: `PosePredictor` → scene pass (per eye) → optional
distortion pass. `m_predict.c` is the reference for quaternion prediction by integrating body-space
angular velocity, and `m_filter_one_euro.c` is the reference for the filter constants.

Monado is C/Vulkan and not portable; nothing is copied.

---

## 6. Audit of the current RealAndriod code

| # | Defect | Location | Required fix |
|---|---|---|---|
| 1 | ARCore opens the camera with `SHARED_CAMERA` + `resume()` while CameraX also binds the camera | `xr/TrackingService.kt:370-383`, `xr/CameraXrBinder.kt:96-150` | One owner: ARCore on the render thread; CameraX only when ARCore is unsupported |
| 2 | `onTrackingAvailable(true)` fires when the anchor is created, not when `TrackingState.TRACKING` | `TrackingService.kt:232-241` | Report state transitions only, from the real tracking state |
| 3 | `XrPose.timestampNs` never set | `TrackingService.kt:249-250` | Use `frame.timestamp`; keep it through the fallback path |
| 4 | One anchor created at the first pose and never recreated after loss | `TrackingService.kt:232-241` | `SpatialWorld` owns the origin; ARCore poses are session-space |
| 5 | Display rotation/size frozen at start | `TrackingService.kt:94-95` | `setDisplayGeometry` on surface change |
| 6 | Window position converted to head space and then multiplied by the view matrix | `StereoRenderer.kt:327-341` | Model = `T(pos)·R(q)·S(w,h,1)` in world space; MVP = `P·V·M` |
| 7 | Window model matrix has no rotation → billboards | `StereoRenderer.kt:331-338` | Apply the stored quaternion |
| 8 | Mono rendering only; class named StereoRenderer | `StereoRenderer.kt:225-239` | Mono + SBS eye layouts with per-eye view matrices, optional distortion |
| 9 | Hit testing uses screen rectangles at a fixed depth, ignoring head pose | `XrInteraction.kt:79-88`, `XrMath.kt:37-66` | World-ray / plane hit test in `SpatialWindowManager` |
| 10 | Launcher is a Compose overlay in screen pixels | `XrScreen.kt:389-440` | 3D launcher panel attached to the palm pose |
| 11 | App list hardcoded to six packages | `XrScreen.kt:77-84` | PackageManager catalogue in `AndroidAppBridge` |
| 12 | No persistence, no window model | `XrState.kt:8-17` | `SpatialWindow` + `LayoutStore` |
| 13 | IMU "correction" patches quaternion components with filtered accelerometer values | `TrackingService.kt:589-595` | Correct tilt with a slerp toward the gravity-derived rotation, yaw preserved |
| 14 | `stop()` clears fields that the posted teardown still reads | `TrackingService.kt:135-145` | Tear down first, then null fields, on one thread |

---

## 7. Target architecture

### Coordinate conventions

Right-handed, +X right, +Y up, -Z forward. ARCore session space is gravity-aligned, Y up. The
world frame is defined by a software origin: `head = inverse(origin) · sessionPose`. A window stores
`pose = (position, rotation)` and `(widthMeters, heightMeters)`. Renderer:

```
V = inverse(headPose)                      // world -> head (camera) space
V_eye = T(±ipd/2, 0, 0) · V                 // stereo only
M_window = T(position) · R(rotation) · S(width, height, 1)
MVP = P_eye · V_eye · M_window
```

No `worldToHeadSpace` in the model path. Panel orientation is a stored quaternion, normally built
with `lookAt(position, headPosition)` at spawn so the panel faces the user and then stays fixed.

### Modules

**TrackingService** (façade, sensor thread + GL thread)
- Owns the gyro/accelerometer listener and the IMU fallback.
- `start(context, listener)`, `stop()`, `onArCoreFrame(TrackingFrame)`,
  `onArCoreTracking(Boolean)`, `@Volatile source: TrackingSource`.
- Fuses: ARCore pose (position + heading) at ~30 Hz, gyro integration at sensor rate to fill
  rotation between fixes, prediction to display time (clamped ≤ 40 ms), tracking-loss timeout.
- Publishes `XrPose` with `timestampNs`, `isTracking`.
- IMU mode: gyro integration + gravity tilt correction by world-space slerp; position frozen at
  zero; always `isTracking = false` (3DoF, never faked 6DoF).

**ArCoreTracking** (GL thread)
- `Session(SHARED_CAMERA)`, Camera2 shared camera, `setCameraTextureName`, `update()` on the GL
  thread, publishes pose + view/projection matrices, exposes the ARCore `SurfaceTexture` and a CPU
  `ImageReader`.
- No `session.resume()` until the camera device and capture session are configured.

**SpatialWorld**
- `WorldOrigin` (pure, tested): first pose = origin, recenter, tracking-loss freeze, IMU rotation
  delta with frozen position.
- `SpatialWindowManager` (pure, tested): window model, add/remove/move/resize/focus, world-ray
  hit test, `LayoutStore` persistence.
- `LayoutStore`: versioned JSON in DataStore preferences.

**AndroidAppBridge**
- `PackageManager.queryIntentActivities(MAIN/LAUNCHER)` → `AppEntry(packageName, label, icon)`,
  recents/frecency, launch on a hosted display.
- Manifest: `<queries>` intent filter for launcher activities (not `QUERY_ALL_PACKAGES`).

**StereoRenderer**
- `EyeLayout { MONO, STEREO_SBS }`; mono default.
- Scene pass per eye into a framebuffer; optional Brown–Conrady distortion + chromatic aberration
  pass; passthrough quad from the ARCore external texture (or CameraX in fallback).
- Pose prediction at draw time; windows drawn from `SpatialWindowManager`.

**Palm launcher**
- Palm pose from MediaPipe landmarks: origin at the wrist, +Y toward the middle knuckle, +Z as the
  palm normal from the index/pinky MCP cross product; distance estimated from palm width
  (`~0.085 m` average adult palm width) and lens focal length.
- Panel attached to the palm with a One Euro filter; open-palm validation (all fingers extended,
  palm facing camera) before showing.

---

## 8. Build order and acceptance criteria

**Stage A — stable tracking, world, one window**
1. `XrTransforms` + `WorldOrigin` + tests.
2. `ArCoreTracking` shared camera controller; `TrackingService` fusion.
3. `StereoRenderer` world-space windows, mono default, optional stereo/distortion.
4. Acceptance: unit tests green; one window stays fixed while the head rotates; its orientation
   does not change when the head rotates; recenter moves the world without moving windows.

**Stage B — windows, apps, launcher**
5. `SpatialWindowManager` + `LayoutStore` + tests.
6. `AndroidAppBridge` catalogue and hosted launch.
7. Palm launcher + world-ray interaction; remove the screen-space overlay.
8. Acceptance: independent windows at different depths and orientations; layout restored after
   restart; launcher summoned by an open palm and follows it; pinch selects.

---

## 9. Attribution

- PhoneXR — Apache-2.0, Copyright Safeer1877 and contributors.
- CardboardXR — Apache-2.0, Copyright Bren Poly and contributors; its optics code is itself a port
  of the Google Cardboard SDK (Apache-2.0).
- Pocket XR — GPL-3.0. Architecture reference only; no code copied.
- Monado — BSL-1.0, Copyright Collabora Ltd. and contributors. Algorithms (prediction, One Euro)
  reimplemented independently.

Where an algorithm is derived from a permissive source, the derived file states the origin in its
KDoc.

---

## 10. Implementation status

Both stages are implemented and unit tested.

### Modules

| Module | File | Notes |
|---|---|---|
| Pose math | `xr/XrTransforms.kt` | Pure, tested: compose/inverse, matrices, slerp, `lookAt`, `yawOnly`. |
| ARCore 6DoF | `xr/ArCoreTracking.kt` | GL-thread session, external camera texture, `updateMode = LATEST_CAMERA_IMAGE`, pause/resume flags, no second camera owner. |
| IMU fusion | `xr/TrackingService.kt` | Gyro integration between ~30 Hz fixes, gravity tilt corrected by a world-space shortest-arc slerp (yaw preserved), 300 ms tracking-loss timeout, no faked translation. |
| World frame | `xr/SpatialWorld.kt` | `WorldOrigin` is pure and tested: first pose = origin, recenter, freeze on loss, IMU rotation-only. |
| Windows | `xr/SpatialWindow.kt`, `xr/SpatialWindowManager.kt` | Cartesian SE(3) poses, per-window plane ray hit test, focus, move, resize, spawn-in-front. |
| Persistence | `xr/LayoutStore.kt` | Versioned JSON (`realandriod-layout` v1) in app storage, atomic write. |
| Apps | `bridge/AndroidAppBridge.kt` | `queryIntentActivities(MAIN/LAUNCHER)`, label + icon; no hardcoded list. |
| Launcher | `xr/LauncherState.kt` | Palm pose from landmarks, depth from apparent palm width, EMA smoothing, generated icon-grid texture. |
| Interaction | `xr/XrInteraction.kt` | World-space ray from the fingertip, window-plane drag, launcher selection, UV tap injection. |
| Rendering | `xr/StereoRenderer.kt` | MONO default, STEREO_SBS + IPD, optional Brown–Conrady post pass, ARCore passthrough, world-space window matrices. |
| Hand frames | `hands/ArCoreHandSource.kt`, `hands/CameraImageConverter.kt` | MediaPipe on ARCore CPU images when ARCore owns the camera. |
| Device glue | `ui/XrScreen.kt`, `xr/XrView.kt` | Camera ownership handoff (ARCore ↔ CameraX), layout restore/persist, recenter. |

### Verification

- `./gradlew :app:assembleDebug :app:testDebugUnitTest` is green with JDK 21.
- Tests: `XrTransformsTest` (9), `WorldOriginTest` (6), `SpatialWindowTest` (9), plus existing
  `CameraProjectionTest`, `XrMathTest`, `FrameStatsTest`.

### Known limits / next steps

- After an app pause ARCore may relocalize into a new coordinate frame; windows are persisted in
  the saved world frame, so a relocalization can shift them. ARCore `Anchor` persistence would fix
  this and is the natural next step.
- The stereo distortion pass is implemented (FBO + radial warp) but disabled by default, matching
  the lens-less headset.
- `LaunchDisplay`-style task routing (Pocket XR) is not implemented; an app that starts itself on the
  phone display is not moved back automatically yet.
