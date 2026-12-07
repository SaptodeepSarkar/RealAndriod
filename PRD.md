# RealAndriod — Product Requirements Document (PRD)

**Version:** 0.1 (design lock)
**Status:** Draft for build
**Owner:** solo developer
**Reference device:** OnePlus Nord CE6 (Android 16), graceful on older devices

---

## 1. Vision

Make any Android phone in a cheap Cardboard headset feel like a true mixed-reality computer:
your real room stays visible, and **your real apps float around you** as glassy, resizable
windows you control with your hands.

**Tagline:** *Reality in Android.*

---

## 2. Problem

Phone-based VR is a content silo — you enter a headset and lose access to the rest of your
phone. Real XR headsets (Vision Pro, Quest passthrough, Android XR) show the world *and* your
apps, but cost a thousand+ dollars. There is no way to get "passthrough + floating real apps"
on a $300 phone you already own.

## 3. Target user

- Curious tinkerers / early adopters with a Cardboard headset and an Android phone.
- People who want a private "spatial desktop" for media, reading, and light work.
- Comfortable sideloading an APK (this is not a Play Store product).

## 4. Non-goals (MVP)

- Not a Play Store app (deliberate; enables Accessibility input injection).
- No voice control (deferred).
- No true room mapping / persistent per-room anchors (deferred; needs reliable SLAM).
- No multi-user / networking.
- No 6DoF hand *position* precision guarantees; hands are cursor-level, not fine manipulation.
- No support for games/apps that require their own precise touch (they go fullscreen).

---

## 5. Hero experience (golden path)

1. User launches RealAndriod. **Camera permission** is requested on launch (cannot proceed without).
2. **Onboarding** (3 phases) explains: XR passthrough + floating apps → hand tracking → permissions.
3. **Greetings** screen: "Rotate to landscape and place the phone in your headset," with a rotate animation over live camera.
4. User is in the **XR scene**: real room via passthrough, a default arrangement of windows.
5. User opens **left palm** (fully extended, palm to camera), **looks at it** → the **palm launcher** blooms as a vertical watch-style list.
6. User points **right index finger** → a cursor appears on the focused surface; moves over an app; **pinches** → the app spawns as a floating window.
7. The window has a **glowing outline**, a **top grab bar** (move), a **2-dot action button**, and **bottom-corner resize handles**.
8. User **pinches the top bar and drags** → window moves. **Pinch a corner and drag** → resizes. **Pinch inside** → scrolls (quick pinch = click).
9. User **pinches** the app and hits Play on a DRM video → **Theater mode**: the XR scene is handed off and the real app is shown fullscreen on the actual phone screen (seen through lenses). Scene snapshot saved in memory.
10. User **claps** → back to the XR scene with every window exactly where it was.

---

## 6. Feature requirements

### 6.1 Passthrough & rendering
- **F-1** Live back-camera passthrough fills the view, stereoscopically (one image per eye).
- **F-2** The image is correctly aligned per eye (interpupillary distance + lens distortion correction).
- **F-3** Scene renders at a stable frame rate with motion-to-photon **≤ 80 ms** target.
- **F-4** Visuals are **battery-first**: adaptive resolution/FPS, hand tracking paused when idle.

### 6.2 Tracking & anchoring
- **F-5** Head rotation (3DoF) with low latency and no jitter.
- **F-6** Panels are **torso-anchored**: they follow body translation (walk/lean) but **ignore head rotation** (look around freely; panels don't chase your face).
- **F-7** On ARCore-certified devices, use ARCore for translation; on others (Nord CE6), use a smoothed IMU estimator with gentle re-centering to hide drift.
- **F-8** "Recenter" action re-aligns the scene in front of the user (via action button / gesture).

### 6.3 Floating windows (real apps)
- **F-9** Spawn any installed launchable app as a floating window via the palm launcher.
- **F-10** Window chrome: thin **outline border**; **top grab bar → move**; **2-dot action button → actions**; **bottom two corners → resize**.
- **F-11** Action button menu: Close, Fullscreen/Theater, Pin (lock position), Recenter this window, opacity (optional).
- **F-12** Windows render live app content via screen capture (see SPEC).
- **F-13** Windows can overlap; focused window is on top with a brighter outline.
- **F-14** DRM-protected / secure content is detected → Theater hand-off (see 6.4).

### 6.4 Theater mode (DRM / fullscreen)
- **F-15** Triggered by: user pressing Fullscreen, OR a secure/DRM surface being detected, OR playback starting (MediaSession active).
- **F-16** On entry: save an in-memory **scene snapshot** (open apps, positions, sizes, focus), then reveal the real app fullscreen on the true phone display (viewed through lenses). Nothing is captured, so DRM is perfect.
- **F-17** On exit (clap / home): restore the exact scene snapshot.
- **F-18** Snapshot is **in-session only** (persist across app restart is a non-goal for MVP).

### 6.5 Hand tracking & input
- **F-19** MediaPipe Hand Landmarker tracks both hands, **on demand** (reduced resolution/FPS; off in theater and when idle).
- **F-20** **Right index fingertip → cursor** projected onto the focused panel/launcher/widget.
- **F-21** **Pinch (thumb+index) → click.**
- **F-22** **Index slides down to the base of the thumb → Back** on the focused app/screen.
- **F-23** **Context-aware pinch-grab**: pinch on border → resize; pinch on top bar → move; pinch inside content → scroll (quick pinch = click).
- **F-24** **Clap both hands together → Home / overview**: pull back to see all windows; pinch a window to focus.

### 6.6 Palm launcher
- **F-25** Summon condition: **left hand fully visible, palm facing camera, all fingers fully extended, and head-gaze pointed at the palm.** Any curled finger cancels it.
- **F-26** Layout: **vertical watch-style list** of installed apps (+ recents), rendered on/above the palm.
- **F-27** Right index cursor hovers items; pinch opens the app as a new window.
- **F-28** Launcher dismisses when palm closes, head looks away, or an app is opened.

### 6.7 Onboarding & permissions
- **F-29** **Camera** permission at launch; app cannot proceed without it.
- **F-30** 3-phase onboarding (features → hand tracking demo → permissions).
- **F-31** **Greetings** screen every launch after onboarding: rotate-to-landscape + headset animation.
- **F-32** **No dead ends**: every permission has a path to system settings; the app re-checks on return.

### 6.8 Visual identity
- **F-33** Dark **glassmorphic cosmic** theme: frosted translucent panels, thin luminous outlines, rounded corners, soft depth shadows, subtle particle backdrop, **one vivid accent** (electric blue/violet).
- **F-34** Motion: pulse-to-confirm, element expansion (don't replace), cross-fade with blur, rubber-band scroll, staged focus (blur/blackout background). (From `UseFull Stuff/UI Components`.)

---

## 7. UX flows

### 7.1 First launch
```
Launch → Camera permission (blocking)
      → Onboarding P1 (features) → P2 (hand demo) → P3 (permissions, no dead ends)
      → Greetings (rotate to landscape + headset)
      → XR Scene (default layout)
```

### 7.2 Summon & open
```
Open left palm (fingers extended, palm to cam) + head-gaze at palm
      → Launcher list blooms on palm
      → Right index cursor → hover app → pinch → window spawns
      → Launcher hides
```

### 7.3 Manipulate
```
Pinch top bar + drag     → move window
Pinch bottom corner+drag → resize window
Pinch inside + drag      → scroll content
Quick pinch inside       → click
Index down to thumb base → back
Clap both hands          → home / overview
```

### 7.4 Theater round-trip
```
Fullscreen / DRM detected / playback starts
      → snapshot scene (memory)
      → real app fullscreen on phone display behind lenses
      → clap / home
      → restore snapshot
```

---

## 8. Acceptance criteria (MVP)

- [ ] Camera passthrough renders stereoscopically with correct eye alignment.
- [ ] Motion-to-photon measured **≤ 80 ms** on Nord CE6 at target FPS.
- [ ] A real third-party app can be launched, captured, and displayed as a movable/resizable window.
- [ ] Pinch-cursor can **click inside** the captured app (Accessibility injection working).
- [ ] DRM app (e.g., Netflix) enters Theater and renders perfectly fullscreen; clap restores scene.
- [ ] Palm launcher appears only under the full summon condition.
- [ ] Hand tracking auto-pauses in Theater and when idle (measurable battery saving).
- [ ] Onboarding has no dead ends; every permission recoverable.
- [ ] No frame drops below target during a 10-minute passthrough session (thermal check).

---

## 9. Success metrics (personal project)

- Motion-to-photon latency under budget on reference device.
- 10-minute session without thermal throttle to unusable levels.
- The "golden path" (launch → open app → watch → clap → restore) works end-to-end.
- Battery drain acceptable for ~30–40 min sessions on 7500 mAh.

---

## 10. Risks

| Risk | Impact | Mitigation |
|------|--------|-----------|
| VirtualDisplay/freeform app launch restricted on OnePlus | Core feature fails | Spike first; fallback to single-app MediaProjection (Android 14+) |
| Accessibility injection latency/accuracy | Clicks feel bad | Tune; batch; provide fullscreen hand-off as escape hatch |
| DRM/secure surface black in capture | Movies black | Theater hand-off (already the design) |
| IMU torso drift | Panels slide | Smooth + re-center; ARCore where available |
| Hand tracking heat/drain | Short sessions | On-demand, low-res, pause in Theater/idle |
| Stereo latency/judder | Nausea | Timewarp, high refresh, correct lens distortion |
| Android/OEM restrictions change | Breakage | Pin to known Android versions; feature-detect |

---

## 11. Out of scope / future

- Voice commands (on-device fixed grammar).
- Persistent per-room anchors (needs real SLAM).
- Cloud/natural-language control.
- 6DoF controllers.
- Multi-window spatial audio.
- Android XR device support.
