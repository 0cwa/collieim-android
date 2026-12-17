# Criteria rule builder screenshots

Captured from `CollieRuleBuilderDeviceTest` on an Android 15 (API 35) emulator
at source commit `0f604d5eba26ef3d43f9e2b3b9fbe5b59d821148` (TrailBlazer Beta).
The fixture renders the reusable `CollieRuleBuilder` inside the app's
instrumentation activity over 8 synthetic chats (5 direct, 3 group).

## Before

- `before-initial.png`: Empty draft before the rule-builder polish, showing plain unstyled preview text (`group` / `Doesn't match`) with no avatars, no pill badges, and no row cap.
- `before-inspector.png`: Exception rule and inline `Why did or didn't this match?` inspector before the polish, with plain unstyled row text and no selected-row container highlight.

## After

- `initial.png`: Empty draft after the polish, showing the grouped preview card capped at 6 rows with 28dp circular chat avatars, `Skipped` pill badges, and the `Show all (8)` toggle button.
- `matched-mode.png`: Two active conditions showing the `Match all` / `Match any` segmented toggle, `Sort` controls, and the live preview sorting matched groups (`Design`, `Hiking`, `Family`) first with `Match` pill badges above `Skipped` direct chats.
- `inspector.png`: Exception rule excluding groups with the selected `Design` row highlighted and the inline `Why did or didn't this match?` inspector expanded beneath it.

## Build and device metadata

- Source commit: `0f604d5eba26ef3d43f9e2b3b9fbe5b59d821148`
- Beta app APK SHA-256: `9eb5a0d6113d210623939fdb64433510cb8d472783b5816ab08f916fa01494f8`
- Beta test APK SHA-256: `c990285b45e1c33779fbce4c181c308c6cc33c8bf6633a5736fcb810168a991d`
- Device: `CollieRecovery_API35` (Android 15, API 35), `1080 × 2400` pixels.
