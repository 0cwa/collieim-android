# Smart chat tabs screenshots

Captured from `CollieSmartChatTabsDeviceTest` (4/4 passing) on an Android 15 (API 35) emulator
at source commit `f3c6eb931f2f946271ee051e048e27ad1383d05b` (TrailBlazer Beta).
The fixture seeds the shared smart chat tabs acceptance chats (`Book club`, `Family`, `Work`,
`Night shift` muted, and one direct chat) along with the `Small` and `Unread` folders and the
`Other` catch-all tab.

## Before

- `before-create-folder.png`: Folder editor (`Edit folder`) before wiring advanced rules, showing only the simple automatic rules controls (`Direct messages` toggle and group-size choices) with no `Advanced rules` switch.
- `before-catch-all-sheet.png`: Catch-all tab editor sheet before polish, with no grapheme counter, no trailing clear icon, and `Save` enabled even when unchanged.

## After

- `after-create-folder-simple.png`: Folder editor (`small-rule` checkpoint) showing the `Advanced rules` button beside `Automatic rules`, proper `TopAppBar` insets, and the non-overlapping `Save` bar below the scrolling list.
- `after-create-folder-advanced.png`: Folder editor switched into advanced rules (`advanced-rules-editor` checkpoint), showing `CollieRuleBuilder` wired into `CreateFoldersFragment` with compiled rules (`Chat type is group`, `Group size at most 6`), `Sort` and `Pinned first` controls, and live preview rows (`Book club`, `Family`) with real group avatars and `Match` pill badges unobstructed above `Save`.
- `after-catch-all-unchanged.png`: Polished catch-all tab editor (`catch-all-editor` checkpoint) opened on an unchanged configuration, showing the `0 / 32` grapheme counter and disabled `Save` button.
- `after-catch-all-edited.png`: Polished catch-all tab editor (`catch-all-polished` checkpoint) after typing `Later`, showing the `5 / 32` grapheme counter, trailing clear (`×`) icon, and enabled `Save` button.

## Build and device metadata

- Source commit: `f3c6eb931f2f946271ee051e048e27ad1383d05b`
- Beta app APK SHA-256: `30cfee4c59bda81482a94a2c2e7a4a4fb5b2a6852287fa4f451ff00616713c2f`
- Beta test APK SHA-256: `a1fa23190ada7050b9b41912a0b3c4e42bee019cfbc9eaef19adb61b1c109aaa`
- Device: `CollieRecovery_API35` (Android 15, API 35), `1080 × 2400` pixels.
