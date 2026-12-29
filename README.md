# CameraX OverlayEffect stall

A minimal app for a CameraX issue: an `OverlayEffect` never draws again when the first camera
frame of a session arrives before the effect's output surface.

## Status: fixed upstream

- Issue: [issuetracker.google.com/issues/601253641](https://issuetracker.google.com/issues/601253641),
  reported and marked fixed on 2026-12-29.
- Fix: [android-review.googlesource.com/4539765](https://android-review.googlesource.com/4539765),
  merged to `androidx-main`. `onFrameAvailable` now latches the frame before it checks for an
  output surface, as the report suggested.

Affects 1.7.0 and 1.8.0-alpha01; fixed in releases cut from `androidx-main` after 2026-12-29.

## Versions

CameraX 1.7.0 (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`,
`camera-effects`).

## Steps

1. Install and open the app, and allow the camera. The preview shows with a yellow "overlay N"
   text, and both counters rise.
2. Tap **Bind**. The same, every time.
3. Tap **Bind, then block main thread**. The app binds, then sleeps on the main thread for 1 s.

## Expected

The preview and the overlay come back once the main thread is free.

## Actual

The preview stays empty. "Camera frames" keeps rising, "Effect draws" stays at 0, and the status
shows STALLED. Now and then one frame is drawn first and the preview freezes on it, with "Effect
draws" at 1. Either way it lasts until the use cases are bound again (tap **Bind**).

The same lines go to logcat under the tag `OverlayStall`.

## Cause

`androidx.camera.effects.internal.SurfaceProcessorImpl#onFrameAvailable` returns without calling
`updateTexImage()` while it has no output surface. A `SurfaceTexture` announces a new frame only
after the pending one was latched, so one frame that arrives early leaves the effect waiting for
ever. The output surface is delivered through the main thread, so a busy main thread while the
session starts is enough.
