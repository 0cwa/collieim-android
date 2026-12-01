## Preview self-hosted encrypted backups

TrailBlazer can now upload encrypted backups to a compatible HTTPS server you run. In **On-device backups**, pair using a one-time offer from your server. You can upload on your backup schedule, use **Back up now**, and check when an upload completes.

Uploads follow Collie’s proxy settings, and the backup schedule continues after recovery key rotation. Keep a separate copy of your current recovery key. Disconnecting stops future uploads and leaves the backups already saved on the server.

## Connection fixes

- Proxy settings keep your latest choice. During registration, the CAPTCHA waits until your configured proxy is ready.
- UnifiedPush relay setup is easier to retry if interrupted. Fixed setup after V2 backup restores.

## Also in TrailBlazer

Choose a palette or **Pure black** in Appearance. The **Links** tab shows shared links even with previews off. You can free space by removing local attachments while keeping their messages and choose whose group additions to accept automatically.

## Updating TrailBlazer

TrailBlazer’s updater now uses the same F-Droid repository as Collie Stable. The two apps have separate packages. If your TrailBlazer installation still uses the former repository, install `trailblazer-beta.apk` over your existing beta or update through the shared repository. [Collie F-Droid repository](https://repo.collie.im/fdroid/repo/)

[All changes since TrailBlazer beta1](https://github.com/0cwa/collieim-android/compare/trailblazer-v8.37.3-1-beta1...trailblazer-v8.37.3-1-beta2)
