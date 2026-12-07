# RealAndriod — Roadmap (solo, part-time, phased)

The order is chosen to **kill risk first**: prove the impossible parts on the actual reference
device before investing in UI. Each phase ends with a concrete, demoable result and a go/no-go.

---

## Phase 0 — Feasibility spikes (the make-or-break week(s))

**Goal:** answer "can this even work on a Nord CE6?"

- [ ] **S0.1** Create a `VirtualDisplay`, launch a third-party app onto it, mirror to a
      `SurfaceView`. (Strategy A)
- [ ] **S0.2** Android 14+ **single-app MediaProjection** capture of a chosen app while our
      app is foreground. (Strategy B — likely the winner)
- [ ] **S0.3** Confirm a **secure/DRM** app captures as black (validates Theater need).
- [ ] **S0.4** Minimal **AccessibilityService** that dispatches a tap at a coordinate; measure
      whether it lands correctly on the captured app.
- [ ] **S0.5** ARCore availability on Nord CE6 (`checkAvailability`) → decides tracking path.
- [ ] **S0.6** MediaPipe Hand Landmarker at ~480 px / 20 fps on Adreno 810: FPS, latency, heat.

**Exit criteria:** a decision doc: which capture strategy, whether injection works, ARCore yes/no.
**If both capture strategies fail on the device → pause and re-plan** (device qualification list or
pivot to "own panels + fullscreen hand-off" only).

---

## Phase 1 — The XR shell (passthrough + tracking + stereo)

- [ ] CameraX passthrough → GL background quad.
- [ ] Stereo renderer with IPD + lens distortion preset.
- [ ] Gyro 3DoF rotation (`GAME_ROTATION_VECTOR`) + asynchronous timewarp.
- [ ] Torso-relative anchoring (panels follow translation, ignore head rotation).
- [ ] IMU translation estimator + Recenter action.
- [ ] Frame timing HUD; measure **motion-to-photon** on device.

**Demo:** put phone in headset, see the room, look around smoothly, a test cube stays torso-anchored.
**Gate:** latency ≤ 80 ms, no nausea, 10-min thermal OK.

---

## Phase 2 — Windows, chrome, and real apps

- [ ] Panel system: textured quads, z-order, focus.
- [ ] Capture pipeline from Phase 0 wired into panels (live app content).
- [ ] **Window chrome**: thin outline, top grab bar (move), 2-dot action button, bottom corners (resize).
- [ ] Action menu: Close, Fullscreen/Theater, Pin, Recenter.
- [ ] Spawn any app (temporary 2D picker first; palm launcher comes in Phase 3).
- [ ] Basic drag/resize with touch or a simple pointer (before hands).

**Demo:** open Instagram/YouTube as a floating window; move and resize it; interact.

---

## Phase 3 — Hands, cursor, gestures, palm launcher

- [ ] MediaPipe two-hand tracking, on-demand, downscaled.
- [ ] Right index **cursor** → hit-test panels/chrome/launcher.
- [ ] **Pinch = click**; **index-to-thumb-base = Back**.
- [ ] **Context-aware pinch-grab**: border=resize, top bar=move, inside=scroll/click.
- [ ] **Clap = Home/overview**.
- [ ] **Palm launcher**: open-palm + head-gaze summon; vertical watch-style list; pinch to open.
- [ ] Accessibility injection for click/scroll/back into real apps, coordinate-mapped per window.

**Demo:** full gesture-only session — open palm, browse, open app, scroll, click, back, clap home.

---

## Phase 4 — Theater + scene snapshot

- [ ] `NotificationListenerService` + `MediaSessionManager` playback detection.
- [ ] Theater controller: snapshot → true fullscreen hand-off → restore.
- [ ] Fullscreen action button path (manual trigger).
- [ ] Return path from fullscreen (clap via Accessibility / overlay Home).
- [ ] Verify DRM apps (Netflix) render perfectly in Theater.

**Demo:** play a DRM movie → theater → clap → everything back.

---

## Phase 5 — Onboarding, permissions, polish

- [ ] Onboarding 3 phases (per `Ui/OnBoarding.md`) with live-camera upper half + overlay video.
- [ ] Greetings screen (rotate + headset animation) every launch (`Ui/Greetings.md`).
- [ ] Permissions flow with no dead ends (deep-links + re-check).
- [ ] Dark glassmorphic design system: tokens, frosted panels, accent, motion rules
      (pulse-to-confirm, expand-don't-replace, blur cross-fade, rubber-band, staged focus).
- [ ] Haptics + sounds.
- [ ] Adaptive quality / thermal throttling / battery profiling.

---

## Phase 6 — Release (sideload)

- [ ] Signed APK + website/private downloader.
- [ ] First-run diagnostic ("does your device support capture? hands? ARCore?").
- [ ] Device qualification list (what works where).
- [ ] Privacy note: everything on-device, camera/mic never uploaded.

---

## Deferred / future

- On-device voice commands (fixed grammar).
- Persistent per-room anchors (needs real SLAM).
- Cloud/LLM natural-language control.
- Android XR device support.
- Multi-window spatial audio.

---

## Time shape (part-time)

- Phase 0: 1–2 weeks (spikes, could be evenings).
- Phase 1: 2–4 weeks.
- Phase 2: 3–5 weeks.
- Phase 3: 4–6 weeks (hands are fiddly).
- Phase 4: 1–2 weeks.
- Phase 5: 3–5 weeks.
- Total to a solid sideload v1: roughly **4–6 months part-time**, front-loaded by Phase 0 outcomes.
