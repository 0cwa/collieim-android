# Isolated incoming thumbnail prototype

This is a TrailBlazer Beta prototype for the internal, opt-in V2 media renderer's conversation thumbnail request in `V2ConversationItemThumbnail.presentThumbnail`. It routes advertised `image/jpeg` and `image/png` thumbnails through an Android isolated service. It does not isolate other image paths.

## Protected path

The host uses the stored attachment dimensions for layout, then creates an explicit `IsolatedThumbnailModel`. The model loader calls the existing attachment database or blob stream APIs directly. That preserves the host's attachment decryption while avoiding `DecryptableStreamLocalUriFetcher.isSafeSizeMemoized`, which calls `BitmapUtil.getDimensions` and would parse the image before isolation.

The host sends only decrypted bytes through a pipe. The service checks the advertised JPEG or PNG signature and terminator before probing the format with Android's decoder, reads EXIF orientation, decodes and scales JPEG or PNG content, and normalizes output to sRGB. It returns dimensions, packed big-endian ARGB_8888 pixels, and a pixel pipe. The host validates dimensions, stride, byte count, format, and the exact pixel stream before copying pixels into a host-owned `Bitmap`.

Input is capped at 12 MiB, output at 512 Ki pixels, target dimensions at 2048 pixels, concurrent work at one request, and bind/decode/pixel-read waits are bounded. The selected Glide request disables both disk and memory caching. A failed, rejected, timed-out, or disconnected worker fails the typed model request; it cannot retry the same model through `DecryptableUri` or a host image decoder. The existing blur placeholder remains on its original request. The host includes the current vault-lock generation in each Glide model key, closes active transfer descriptors at lock, and checks that generation in both the fetcher and the main-thread delivery listener.

The service is declared only by the `beta` build type and is unexported with `android:isolatedProcess="true"`. In TrailBlazer, `ApplicationContext.attachBaseContext` checks UID identity before initializing preferences and `onCreate` returns before database, account, dependency, and decoder initialization. API 27 uses `Process.myUid()` against the owning UID in `Context.getApplicationInfo().uid`; API 28 and later also require agreement with `Process.isIsolated()`. The service exits shortly after its one-request binding is released so decoded buffers and native allocations do not remain in an idle worker.

## Not covered

Stable does not use this route. Beta requests without an exact JPEG/PNG content type, other image formats, animated images, video thumbnails, stickers, avatars, link previews, media viewer requests, and other Glide consumers remain on existing paths. A missing `thumbnailUri` also has no image decode request. MIME mismatches that enter the typed path fail closed; an unknown or unsupported advertised type remains outside this prototype.

## Validation status

`ThumbnailPixelContractTest` covers accepted JPEG/PNG metadata and rejects malformed dimensions, wrong stride or length, unsupported formats, oversized results, and output exceeding the requested dimensions. All five tests passed on the JVM after compiling the contract and its test with Kotlin 2.3.21 and running JUnit 4.13.2 via `org.junit.runner.JUnitCore org.thoughtcrime.securesms.glide.isolated.ThumbnailPixelContractTest`. The worker, generated Binder stub, startup helper, and `IsolatedThumbnailServiceInstrumentedTest` also compiled separately against Android SDK 37. The Java 21 Gradle build completed `:app:assembleProdWebsiteBeta :app:assembleProdWebsiteBetaAndroidTest` with `-PcollieBetaInstrumentation=true`. The two APKs from that build were installed together on API 27 and API 35. `IsolatedThumbnailServiceInstrumentedTest` ran one test successfully on each device, including transparent PNG pixels and PNG bytes rejected under advertised JPEG. ActivityManager reported the app and worker UIDs as `u0a59` and `u0i0` on API 27, and `u0a209` and `u0i1` on API 35.

Further runtime validation remains necessary for app-private file/database and socket denial, real JPEG/PNG orientation/transparency/color output, malformed and oversized inputs, mismatch rejection, worker crash/hang/cancellation, lock teardown, repeated scrolling, and baseline comparisons for latency and memory. API 35 app screenshots are also pending. No runtime or performance claims are made by this note.

Current Signal Android registers `DecryptableUri` as an `InputStreamFactory` model and decodes that stream through Glide; it has no isolated thumbnail model or isolated decoder in that registration. Adoption would need the typed no-fallback path, worker IPC/output validation, early application startup gate, API 27 identity check, and measured lifecycle/performance evidence. See [Signal's current Glide registrations](https://github.com/signalapp/Signal-Android/blob/main/app/src/main/java/org/thoughtcrime/securesms/glide/SignalGlideComponents.java).

The API 35 conversation fixture used a stored synthetic 160 × 160 PNG and the internal V2 renderer. With a two-second bind deadline, both diagnostic runs expired before `onServiceConnected` at 2,015 and 2,019 ms. With a five-second bind deadline, both fixtures rendered the expected pixel. The bind took 1,884 and 2,138 ms, Binder decode took 42 and 39 ms, and the drawable was observed 1,962 and 2,224 ms after requesting the bind. Each run started a fresh app and worker. The second started on the already-running emulator. These measurements do not compare cache hits, memory use, or scroll performance against the existing decoder.

## Proposed Signal design summary for review

**Prototype process isolation for JPEG and PNG conversation thumbnails**

Could Signal evaluate routing one incoming conversation-thumbnail request through an unexported isolated service? The attachment layer would retain authentication and decryption and give the worker a bounded stream. The worker would return validated, size-limited raw pixels through a descriptor. A typed Glide request would bypass the existing host-side bounds check for this path and would fail to the existing placeholder on worker failure. The request would skip encoded disk caching.

The Collie prototype uses its existing Beta build gate and vault state in the host adapter. A Signal experiment would need its own rollout gate and lifecycle adapter. The reusable worker, descriptor contract, cancellation interface, and output validation do not require Collie settings or Molly's passphrase code. Before proposing an upstream patch, verify process startup on Android 8.1 and a current release and measure the effects on scrolling, memory, and thumbnail latency.
