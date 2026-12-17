# Search filter chips screenshots

Captured from `SearchFilterChipsDeviceTest` on a disposable Android 15 (API 35)
emulator for feature commit `9bd6030dbcc` (based on `1abc6a65020`; subsequent
review fixes adjusted non-visual lifecycle/accessibility behavior and were
verified via unit tests and Stable/Beta compilation). Screen security
(`FLAG_SECURE`) was cleared for the capture and restored after the test run.

- `01-before-stable-search.png` — Stable edition search bar with `CollieFlags.searchFilterChips` off (no inline filter chips below `SearchToolbar`).
- `02-before-stable-sheet.png` — Stable edition `SearchFilterBottomSheet` without quick presets or per-field clear controls.
- `03-after-beta-search-chips-empty.png` — TrailBlazer Beta search bar showing the inline `From` and `Date` filter chips below `SearchToolbar` with no `Clear` chip while no filter is active.
- `04-after-beta-sheet-preset-7d.png` — TrailBlazer Beta `SearchFilterBottomSheet` after tapping `Last 7 days`, showing the selected preset chip and per-field clear (`X`) buttons for populated start and end dates.
- `05-after-beta-search-chips-active.png` — TrailBlazer Beta search bar after applying the 7-day range, showing the selected formatted `Date` chip (`Dec 2 – Dec 8`), the active toolbar filter indicator dot, and the conditional `Clear` chip.
- `06-after-beta-sheet-invalid-range.png` — TrailBlazer Beta `SearchFilterBottomSheet` opened with an inverted date range, showing the inline error (`Start date must be on or before end date.`) and the disabled `Apply` button.

- Stable app APK SHA-256: `68cf0d92459d5c899833017bd2222ff27a80dd41b31e6556693a26555e55e626`
- Stable test APK SHA-256: `612e5cb71d59ab4ab0760d4fb59ddf5c23961c45201a036fc412fb50284a261f`
- TrailBlazer Beta app APK SHA-256: `b1e5eb3e7f8ae8b26ad233c16f1e192d99a901fc3c2e3e8fef18a261ffd492f9`
- TrailBlazer Beta test APK SHA-256: `c086685e7b9cf24d2a44329a382ac77819828f36a8d9001827001a940be24c58`
- Device: `SearchFilterChips_API35`, 1080 × 2400 pixels (API 35).
