# HANDOFF.md — RealAndriod

> **Read this file fully before writing any code.**

---

## 0. STOP — this is a NATIVE KOTLIN ANDROID APP, not a web page

If you are about to build an HTML page, a WebView-only prototype, a React/Vite app, or anything
that runs in a browser — **stop**. That is wrong for this project.

RealAndriod is a **native Android application written in Kotlin**, built with Gradle and the
Android SDK, installed as an **APK on a real phone** (reference device: OnePlus Nord CE6,
Android 16), and run **inside a Cardboard VR headset**. It must use the camera, sensors, OpenGL
ES, MediaProjection/VirtualDisplay, MediaPipe and AccessibilityService — none of which work in a
plain web page.

What already exists in this folder:
- `docs/Ui/onboarding-phase-1.html`, `tests/`, `playwright.config.js`, `package.json`,
  `node_modules/` — these are **visual prototyping artifacts only**. They may be used as a
  *design reference* for how onboarding should look, but they are **NOT the product** and must
  not be extended into the app. Leave them, but do not add features to them.
- `README.md`, `PRD.md`, `SPEC.md`, `ANDROID_APIS.md`, `ROADMAP.md`, `SOURCE_NOTES.md` —
  **these are the source of truth.** Read all of them.
- `docs/Workflow/*.canvas` — Obsidian canvas graphs (architecture, interaction model, UI flow).
  Read them as JSON if needed.

**The correct deliverable is an Android Studio / Gradle project that builds a debug APK and runs
on the device.** Start with Phase 0 spikes (Section 8) before any UI.

---

## 1. Project identity

| Field | Value |
|-------|-------|
| Product name | **RealAndriod** ("Reality in Android") — spelling is intentional |
| One-liner | Phone in a Cardboard headset becomes a mixed-reality computer showing real Android apps floating in 3D |
| Distribution | **Sideloaded APK** (website / private downloader). **NOT Play Store.** |
| Reference device | OnePlus Nord CE6 — Android 16 / OxygenOS 16, Snapdragon 7s Gen 4, Adreno 810, 8 GB RAM, 6.78" 1.5K AMOLED, 144 Hz |
| Repo root | `/home/saptodeepsarkar/Projects/Real Andriod` |
| Design origin | `/home/saptodeepsarkar/Projects/Agents/Agents Memory/RealAndriod` |
| Language | **Kotlin** |
| Build system | Gradle (Kotlin DSL) + Android Gradle Plugin |

---

## 2. Full design Q&A (the exact decisions, question by question)

This is the complete interview that produced the design. Each item = the question asked and the
answer chosen. Treat these as binding requirements.

**Q1. What is the target for this build?**
→ *"Production app for broad device support, but actually it will not be uploaded to Play Store;
it will be distributed on a website or private downloader."*
**Meaning:** broad device compatibility, but **sideload distribution**, NOT Play Store.

**Q2. What hardware?**
→ *"Phone in a Cardboard headset. I don't know the exact technical way, but the goal is: the
mobile camera takes in spatial data, the sensors give feel and motion, the app displays the camera
image and renders Android apps like popups/fullscreen like an XR headset. The headset will be made
with cardboard."*
**Meaning:** phone + back-camera passthrough + sensors + floating real apps in a passive Cardboard shell.

**Q3. How should floating "windows" of apps like Netflix/Spotify work?**
→ *"I would go with virtual displays (3 virtual displays). Latency can't go above 70–80 ms per frame."*
**Meaning:** try VirtualDisplay-based capture; **motion-to-photon budget ≤ 70–80 ms.**

**Q4. Given real third-party apps can't be Play-captured, which architecture?**
→ *"I want the user to pin ANY app in 3D space, resize it, pin it again somewhere. I want real
apps. DRM should be intent-based: open Netflix floating, but as soon as playback starts it goes
fullscreen and the panel stuff goes down so DRM doesn't stop it. Also save the world data and only
run hand tracking when needed so no compute is wasted; as soon as the user does back/home gesture,
go back to floating XR mode."*
**Meaning:** real apps pinned/resized in 3D; DRM → fullscreen hand-off; hand tracking on-demand;
gesture returns to XR.

**Q5. Hardware/technical clarification?**
→ (see Q2 — phone in cardboard, camera + sensors + rendered apps)

**Q6. Tracking model (how panels behave when you turn your head vs. walk)?**
First answer: *"apps move with torso movement but are locked for head movement."*
Final confirmed answer: **"Follow torso, ignore head rotation."**
**Meaning:** panels follow body translation (walking/leaning) but do NOT chase head rotation.

**Q7. How to get torso translation on devices like the Nord CE6?**
→ *"Use ARCore if available, IMU fallback."*
**Meaning:** `TrackingProvider` = ARCore when certified, otherwise smoothed IMU estimate.

**Q8. Rendering engine?**
→ *"Whatever achieves the most battery-optimized and lowest latency. Native should work. Add to
docs: aim for the most optimized solution for battery life."*
**Meaning:** **native Kotlin + OpenGL ES**, battery-first.

**Q9. Hand tracking implementation?**
→ *"MediaPipe Hands, on-demand."*
**Meaning:** MediaPipe Hand Landmarker, reduced res/FPS, off during theater/idle.

**Q10. How do users interact with a pinned real-app panel?**
→ *"Outline over every app + a button at the top of the border like Android popups showing what
the window can do; user uses thumb and index finger to navigate and click through apps."*
**Meaning:** window chrome + pinch-to-click into real apps (requires AccessibilityService).

**Q11. Play policy fork (full interactivity vs Play)?**
→ *"I was never making this for the Play Store! I chose 'Play' only because I want it to work on
most devices. It will be on a website / private downloader."*
**Meaning:** **sideload only → AccessibilityService injection is allowed.**

**Q12. DRM/theater model?**
→ *"Theater = real app on the real phone screen behind the lenses."*
**Meaning:** on playback/fullscreen, exit XR, show the real app fullscreen on the phone display
(viewed through lenses) so DRM renders perfectly; restore scene on return.

**Q13. What does "save the world data" mean?**
→ *"When the user enters theater or taps fullscreen, remember where they pinned their apps and
which apps were open, so when they exit they find their apps there."*
**Meaning:** in-memory **scene snapshot** across the theater round-trip.

**Q14. How long does the snapshot live?**
→ *"In-session only."*

**Q15. Voice commands?**
→ *"Skip voice for MVP."*

**Q16. How does a user choose an app to pin?**
→ *"The launcher is the best part. The launcher is shown on the left hand when the palm is fully
open — when the user looks at their left palm the launcher appears, and with their right hand they
scroll and open any app."*

**Q17. Launcher summon trigger (no eye tracking in cardboard)?**
→ *"Open left palm + head-gaze at it."* Plus: *"the launcher should open when the left hand is
fully visible AND the palm faces the camera AND it's fully stretched — if any finger is curled,
don't launch."*

**Q18. Launcher layout?**
→ *"Vertical list / watch-style menu."*

**Q19. Scroll & select mechanism?**
→ *"Right index finger position is projected as a cursor on every app/panel/widget. A pinch with
thumb and index means click. Index finger going down to the base of the thumb means back on that
focused app/screen."*

**Q20. Scrolling and moving/resizing windows?**
→ *"Pinch and grab is context-aware: pinch on borders → resize; on the top → move; inside the app
→ scroll."*

**Q21. Home/overview gesture?**
→ *"Clap both hands together (touching the two hands)."*

**Q22. Window chrome (answered with a reference image):**
→ *"The border and the 2 dots that is the action button, the bigger top bar is to move, and the
bottom two corners are for resize."*
**Meaning:** thin outline border; **2-dot action button**; **top grab bar = move**;
**bottom two corners = resize**. Visual north star: dark, glassy, rounded floating Android-style
cards (like an Android freeform window over a cosmic wallpaper).

**Q23. Visual identity?**
→ *"Dark glassmorphic, cosmic + one accent."*

**Q24. Team & timeline?**
→ *"Solo, part-time, phased."*

**Q25. Product name?**
→ *"RealAndriod — I wrote it that way because 'reality in Android'."* (Keep the spelling.)

---

## 3. Locked decisions (one table)

| # | Area | Decision |
|---|------|----------|
| 1 | Distribution | Sideload APK (website/private). Not Play Store → Accessibility allowed |
| 2 | Hardware | Phone in passive Cardboard shell; back-camera passthrough |
| 3 | Engine | Native Kotlin + OpenGL ES 3.x (battery-first, lowest latency) |
| 4 | Latency | Motion-to-photon ≤ 80 ms |
| 5 | Head tracking | 3DoF gyro (`GAME_ROTATION_VECTOR`) |
| 6 | Panel anchoring | Torso-anchored: follow body, ignore head rotation |
| 7 | Torso translation | ARCore if certified, smoothed IMU fallback |
| 8 | Hand tracking | MediaPipe Hand Landmarker, on-demand |
| 9 | Real app rendering | VirtualDisplay or Android-14 single-app MediaProjection capture |
| 10 | Real app input | AccessibilityService gesture injection |
| 11 | DRM / fullscreen | Theater hand-off to real phone screen |
| 12 | Scene state | In-session snapshot, restored after theater |
| 13 | Launcher | Left open palm (full, palm→camera) + head-gaze → vertical watch-style list |
| 14 | Cursor / click | Right index = cursor; pinch = click; index→thumb-base = back |
| 15 | Grab | Context-aware pinch: border=resize, top bar=move, inside=scroll/click |
| 16 | Home | Clap both hands = overview |
| 17 | Chrome | Outline + top grab bar + 2-dot action button + bottom-corner resize |
| 18 | Voice | Skipped for MVP |
| 19 | Visual | Dark glassmorphic cosmic + one accent |
| 20 | Plan | Solo, part-time, phased |

---

## 4. Tech stack (exact)

| Concern | Choice |
|---------|--------|
| Language | Kotlin (100%) |
| Build | Gradle Kotlin DSL, AGP 8.x, JDK 17 |
| Android SDK | `compileSdk = 36`, `targetSdk = 36`, `minSdk = 31` |
| UI (2D setup/permissions/settings) | Jetpack Compose (Material 3) |
| UI (XR scene) | **OpenGL ES 3.x** via `GLSurfaceView`/custom EGL + `SurfaceView` |
| Passthrough camera | **CameraX** (`Preview` + `ImageAnalysis`) |
| Sensors | `SensorManager` (game rotation vector, linear acceleration, gyro) |
| 6DoF (optional) | **ARCore** (`com.google.ar:core`) feature-detected |
| Hand tracking | **MediaPipe Tasks Vision** — Hand Landmarker (`com.google.mediapipe:tasks-vision`) |
| Capture | `VirtualDisplay` (`DisplayManager`) and/or `MediaProjection` + `MediaProjectionConfig` |
| Input injection | **AccessibilityService** + `GestureDescription` |
| Playback detection | `NotificationListenerService` + `MediaSessionManager` |
| Persistence | In-memory scene snapshot; `DataStore` for settings |
| Async | Kotlin Coroutines + Flow |

> Use these versions only as a starting point; let Android Studio's dependency resolver pick
> current stable versions.

---

## 5. How to set up the Kotlin app (step by step)

### 5.1 Create the project
In Android Studio: **New Project → Empty Views Activity (or Empty Compose Activity)**,
Language **Kotlin**, package `com.realandriod.app`, `minSdk 31`, save to this folder
`/home/saptodeepsarkar/Projects/Real Andriod`.

Do **not** choose a Web/JS template. You need `app/src/main/java` (or `kotlin`) with
`MainActivity.kt`, and Gradle files.

### 5.2 Expected root structure after setup
```
Real Andriod/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/gradle-wrapper.properties
├── gradlew / gradlew.bat
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/realandriod/app/
│       │   ├── MainActivity.kt
│       │   ├── camera/          # CameraX passthrough
│       │   ├── sensors/         # TrackingProvider, ImuTracking, ArCoreTracking
│       │   ├── hands/           # MediaPipe HandLandmarker + gesture classifier
│       │   ├── render/          # OpenGL ES stereo renderer, EGL, shaders
│       │   ├── scene/           # SpatialGraph, Panel, SceneSnapshot
│       │   ├── panels/          # VirtualDisplay / MediaProjection capture → texture
│       │   ├── input/           # Cursor, hit-test, GestureEngine, Injector
│       │   ├── launcher/        # Palm launcher
│       │   ├── theater/         # TheaterController, MediaSession listener
│       │   ├── permissions/     # onboarding, permission gating
│       │   └── ui2d/            # Compose settings/onboarding screens
│       ├── res/
│       │   ├── values/strings.xml, themes.xml, colors.xml
│       │   ├── xml/accessibility_service_config.xml
│       │   └── mipmap-*/...
│       └── assets/              # MediaPipe hand_landmarker.task model
├── docs/                        # (exists) design docs & canvases
├── *.md                         # (exists) README/PRD/SPEC/ANDROID_APIS/ROADMAP
└── prototype-web/               # MOVE the existing html/tests/node_modules here (optional)
```

### 5.3 Move the old web prototype out of the way
Move `onboarding-phase-1.html`, `tests/`, `playwright.config.js`, `package.json`,
`package-lock.json`, `node_modules/`, `test-results/` into a `prototype-web/` folder so they
don't get mistaken for the app. Keep `docs/Ui/onboarding-phase-1.html` as a design reference only.

### 5.4 Gradle files (starting point)

`settings.gradle.kts`
```kotlin
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "RealAndriod"
include(":app")
```

`build.gradle.kts` (root)
```kotlin
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
```

`app/build.gradle.kts` (starting point)
```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.realandriod.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.realandriod.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    // Core / Compose
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Camera
    implementation("androidx.camera:camera-core:1.4.0")
    implementation("androidx.camera:camera-camera2:1.4.0")
    implementation("androidx.camera:camera-lifecycle:1.4.0")
    implementation("androidx.camera:camera-view:1.4.0")

    // MediaPipe hand tracking
    implementation("com.google.mediapipe:tasks-vision:0.10.14")

    // ARCore (optional, feature-detected)
    implementation("com.google.ar:core:1.45.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
```

> Resolve the latest stable versions in Android Studio; the above is a known-good baseline.

### 5.5 `AndroidManifest.xml` (permissions + components)

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-feature android:name="android.hardware.camera" android:required="true" />
    <uses-feature android:glEsVersion="0x00030000" android:required="true" />

    <!-- Core -->
    <uses-permission android:name="android.permission.CAMERA" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

    <!-- App list for launcher -->
    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES"
        tools:ignore="QueryAllPackagesPermission" />

    <queries>
        <intent>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent>
    </queries>

    <application
        android:allowBackup="false"
        android:label="RealAndriod"
        android:theme="@style/Theme.RealAndriod">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:screenOrientation="landscape"
            android:configChanges="orientation|screenSize|keyboardHidden">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- Input injection (sideload only) -->
        <service
            android:name=".input.RealAndriodAccessibilityService"
            android:exported="false"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/accessibility_service_config" />
        </service>

        <!-- Playback / theater detection -->
        <service
            android:name=".theater.PlaybackNotificationListener"
            android:exported="false"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
            <intent-filter>
                <action android:name="android.service.notification.NotificationListenerService" />
            </intent-filter>
        </service>

        <!-- Keep capture/tracking alive -->
        <service
            android:name=".capture.XrForegroundService"
            android:exported="false"
            android:foregroundServiceType="camera|mediaProjection" />

    </application>
</manifest>
```

### 5.6 `res/xml/accessibility_service_config.xml`

```xml
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeAllMask"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:canPerformGestures="true"
    android:canRetrieveWindowContent="true"
    android:accessibilityFlags="flagDefault|flagRequestTouchExplorationMode"
    android:notificationTimeout="100"
    android:description="@string/accessibility_service_description" />
```

Add `accessibility_service_description` to `strings.xml` explaining it powers in-XR clicking.

---

## 6. Build & run

```bash
# from /home/saptodeepsarkar/Projects/Real Andriod
./gradlew assembleDebug          # build APK
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat | grep -i realandriod
```

On the phone (sideload):
1. Install APK.
2. Enable **Display over other apps** (SYSTEM_ALERT_WINDOW).
3. Enable **Accessibility → RealAndriod** (required for clicking into real apps).
4. Enable **Notification access → RealAndriod** (required for theater detection).
5. Ignore battery optimization.
6. Grant camera permission on launch.

---

## 7. API reference map (what to look up, with docs)

| Need | Android API | Official docs |
|------|-------------|---------------|
| Passthrough camera | CameraX / Camera2 | https://developer.android.com/media/camera/camerax · https://developer.android.com/media/camera/camera2 |
| GL rendering | OpenGL ES 3.x, EGL14 | https://developer.android.com/develop/ui/views/graphics/opengl/about-opengl · https://developer.android.com/reference/android/opengl/EGL14 |
| Head rotation / motion | SensorManager, TYPE_GAME_ROTATION_VECTOR, TYPE_LINEAR_ACCELERATION | https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion |
| 6DoF tracking | ARCore | https://developers.google.com/ar/develop |
| Hand tracking | MediaPipe Hand Landmarker (Android) | https://ai.google.dev/edge/mediapipe/solutions/vision/hand_landmarker/android |
| Capture to texture | DisplayManager.createVirtualDisplay, VirtualDisplay | https://developer.android.com/reference/android/hardware/display/DisplayManager · https://developer.android.com/reference/android/hardware/display/VirtualDisplay |
| Launch app on display | ActivityOptions.setLaunchDisplayId / setLaunchWindowingMode | https://developer.android.com/reference/android/app/ActivityOptions |
| Screen capture (Android 14+ single app) | MediaProjection, MediaProjectionConfig | https://developer.android.com/media/grow/media-projection · https://developer.android.com/reference/android/media/projection/MediaProjectionConfig |
| Input injection | AccessibilityService, GestureDescription | https://developer.android.com/guide/topics/ui/accessibility/service · https://developer.android.com/reference/android/accessibilityservice/GestureDescription |
| Playback detection | NotificationListenerService, MediaSessionManager | https://developer.android.com/reference/android/media/session/MediaSessionManager |
| App list / launch | PackageManager queryIntentActivities, getLaunchIntentForPackage | https://developer.android.com/reference/android/content/pm/PackageManager |
| Foreground service types | ForegroundService, camera/mediaProjection types | https://developer.android.com/develop/background-work/services/fgs/service-types |
| 2D setup UI | Jetpack Compose | https://developer.android.com/develop/ui/compose |
| Special-permission deep links | Settings.ACTION_ACCESSIBILITY_SETTINGS etc. | https://developer.android.com/reference/android/provider/Settings |

> When in doubt, prefer the live Android developer docs above over memory. API behavior differs
> by Android version; always feature-detect with `Build.VERSION.SDK_INT`.

---

## 8. What to build FIRST — Phase 0 feasibility spikes

Do these **before** UI. They decide whether the core promise is possible on the Nord CE6.
Each spike is a tiny throwaway screen/test.

1. **S0.1 VirtualDisplay hosting:** create a `VirtualDisplay` via `DisplayManager`, launch a
   third-party app onto it with `ActivityOptions.setLaunchDisplayId`, mirror its surface into a
   `SurfaceView`. Does the app render?
2. **S0.2 Single-app capture (Android 14+):** use `MediaProjection` +
   `MediaProjectionConfig.createConfigForUserChoice()` to capture ONE chosen app while your app
   is foreground. Does it keep updating? → likely the real winner on stock OnePlus.
3. **S0.3 DRM check:** capture a DRM app (Netflix) — confirm it is black. Confirms theater need.
4. **S0.4 Accessibility injection:** minimal `AccessibilityService` that dispatches a tap at a
   coordinate. Does the tap land on the captured app? Measure latency.
5. **S0.5 ARCore availability:** `ArCoreApk.getInstance().checkAvailability()` on the device.
   Record result → picks ARCore vs IMU path.
6. **S0.6 MediaPipe throughput:** run Hand Landmarker on ~480 px frames; measure FPS, latency,
   heat on Adreno 810.

**Record results in a new `Phase0_Results.md`.** Only after this, proceed to the XR shell
(passthrough + stereo + tracking), then windows/chrome, then hands/launcher, then theater,
then onboarding (see `ROADMAP.md`).

---

## 9. Definition of done (MVP)

- [ ] Installs and launches on the Nord CE6 as a Kotlin APK.
- [ ] Live stereoscopic camera passthrough with lens-distortion correction.
- [ ] Motion-to-photon ≤ 80 ms (measured).
- [ ] Panels are torso-anchored (follow body, ignore head rotation).
- [ ] A real third-party app renders live in a floating window.
- [ ] Pinch-cursor clicks **inside** the real app (Accessibility injection).
- [ ] Window chrome: outline + top grab bar (move) + 2-dot action + bottom-corner resize.
- [ ] Palm launcher (open left palm + head-gaze) → vertical list → right index + pinch opens apps.
- [ ] Index→thumb-base = Back; context pinch-grab (border/top/inside); clap = home.
- [ ] Theater hand-off for DRM/fullscreen; clap restores the exact scene.
- [ ] Onboarding (3 phases + Greetings) with no permission dead ends.
- [ ] Hand tracking pauses in theater/idle (measurable battery saving).

---

## 10. Do NOT do these

- ❌ Do not build the product as HTML/CSS/JS or a WebView.
- ❌ Do not target Play Store (Accessibility usage would be rejected; sideload is intended).
- ❌ Do not rely on freeform windows without verifying `FEATURE_FREEFORM_WINDOW_MANAGEMENT`.
- ❌ Do not try to make DRM content visible in capture — use the theater hand-off.
- ❌ Do not run MediaPipe always-on; it must be on-demand.
- ❌ Do not assume ARCore exists on the Nord CE6 — feature-detect.
- ❌ Do not rename the product to "RealAndroid"; keep **RealAndriod**.

---

## 11. Doc index (read these)

| File | What it gives you |
|------|-------------------|
| `README.md` | Overview + locked decision table |
| `PRD.md` | Features (F-1…F-34), UX flows, acceptance criteria, risks |
| `SPEC.md` | Architecture, render pipeline, capture strategies, input, theater, tracking, data model, perf |
| `ANDROID_APIS.md` | Every API + permission + gotchas |
| `ROADMAP.md` | Phase 0→6 build plan |
| `SOURCE_NOTES.md` | Where the design notes live |
| `docs/Workflow/System Architecture.canvas` | Layer diagram |
| `docs/Workflow/Interaction Model.canvas` | Gesture language |
| `docs/Workflow/Ui Flow.canvas` | Screen flow |
| `docs/Ui/OnBoarding.md`, `docs/Ui/Greetings.md` | Onboarding + greeting screen specs |
| `docs/Ui/onboarding-phase-1.html` | Visual prototype — **reference only** |

---

### TL;DR for the builder agent

> Build a **native Kotlin Android app** (Gradle + Android Studio) called **RealAndriod**.
> Do **not** build a web page. Start with the Phase 0 spikes on the Nord CE6 (VirtualDisplay /
> single-app capture / Accessibility injection / ARCore / MediaPipe). Use the architecture,
> gestures and decisions in this file and in `PRD.md`, `SPEC.md`, `ANDROID_APIS.md`, `ROADMAP.md`.
> Camera passthrough + stereo OpenGL + torso-anchored real-app panels + hand-cursor + palm
> launcher + theater DRM hand-off + 3-phase onboarding. Battery-first, ≤ 80 ms latency.
