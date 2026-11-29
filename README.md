# Sagot — offline live quiz app (Kotlin + Jetpack Compose)

Host a quiz from your phone, players join by scanning a QR code with their camera.
Everything runs over local Wi-Fi/hotspot. No internet and no backend.

## Open & run
1. Open this folder in **Android Studio** (Koala or newer). Let Gradle sync (it downloads Gradle 8.7 on first sync).
2. Run on **two real phones** (the emulator has no usable hotspot/camera setup for this).
3. minSdk 26 · targetSdk 34.

## How it flows
**Host:** Home → Host a quiz → My quizzes (create/edit) → Start session → Network setup
→ Lobby (QR code + joined players) → Live question → Leaderboard → … → Session summary (export CSV).

**Player:** Home → Join a quiz → Scan QR (camera) → Nickname → Waiting room
→ Live question → Answer feedback → … → Final result.

## How it works
- **QR generation** – `ui/QrCode.kt` (ZXing). Payload: `sagot://join?h=<ip>&p=<port>&s=<session>&q=<title>`.
- **QR scanning** – `ui/JoinScreens.kt` (CameraX + ML Kit, bundled model, works offline).
- **Host server** – `net/HostSession.kt`: plain TCP server on port 8080 (falls back to 8081/8082/8090), newline-delimited JSON. Owns the game state and scoring.
- **Player client** – `net/PlayerClient.kt`: joins, answers, auto-reconnects. A per-player token + nickname lets a dropped player rejoin with score intact.
- **Keeps running with screen off** – `net/HostService.kt` (foreground service + partial wake lock).
- **Quizzes** – stored on the phone as JSON (`data/Quiz.kt`), 3 sample quizzes are seeded on first launch.

## Scoring
Correct answer = 1000 points, minus up to 50% depending on how late you answered. Ranking = points, then total response time.

## Edge cases handled
No network / hotspot off · camera permission denied (with settings shortcut) · non-Sagot QR codes ·
manual address entry fallback · nickname taken · lobby full (20) · quiz already started ·
host unreachable (auto-retry, then manual Retry) · time expired · host ends session · CSV export failure.

## Notes
- The host phone must be on a network where devices can reach each other (hotspot is the safest).
- Some routers enable "client isolation" which blocks this; use a hotspot then.
