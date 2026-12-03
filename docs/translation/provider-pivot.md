# Via-English offline translation

The existing [v1 translation contract](provider-contract.md) remains the direct route path. The v2 wrappers mirror Collieglot commit `4dda2b465bfeb6286c53a173acaf0bd176ce8358`. [Provider contract](https://github.com/0cwa/Collieglot/blob/4dda2b465bfeb6286c53a173acaf0bd176ce8358/docs/contracts/translation-provider-ipc-v2.md)

TrailBlazer uses `org.collie.translation.ipc.v2.action.TRANSLATE` and the `ITranslationProviderV2` descriptor on the same verified explicit service. It requires the capability response and session to negotiate version 2. A via-English choice requires `pivotTag = "en"` and both directed legs to be ready within that capability snapshot. The picker derives targets for one selected source, excluding the source and English. The chat saves the exact pair and mode with the approved APK digest. A missing leg suspends that choice until the provider reports it ready again.

Each visible eligible message uses one v2 request with `VIA_ENGLISH`. Both legs execute inside Collieglot. TrailBlazer receives only the final text. The same UID, session, request and epoch checks apply at callback and the same foreground, database and opt-in checks apply before rendering. The client never substitutes a direct route for a saved pivot. It sends cancellation and close to the same endpoint that opened its session.

## Build identity

For an approved `org.collieglot.translator` release, commit `collieglotReleaseApkSha256=<reviewed signed APK SHA-256>` in the source revision’s tracked `gradle.properties` before release preparation. The ordinary reproducible host and container recipes both read that source file. Gradle only enables the production approval when the recipe verifies preparation and supplies `collieReleasePrepared=true`. The verifier rejects unrelated property changes during preparation. The client verifies the installed package, current release certificate `1bbe9d70013539dfa950f6042169b28c832cad61cd0dc547573cbdfe92c4ce25`, and exact monolithic APK. Without the approval digest, incoming translation remains off. Both protocols use `dev.davidv.translator.ipc.TranslationProviderService` and the verified v1 onboarding activity.

The local paired tests use `-PcollieBetaInstrumentation=true` and the existing `collieglotDevSignerSha256` and `collieglotDevApkSha256` pins for `org.collieglot.translator.dev`. The beta manifest only queries the package selected at build time. Stable builds have no provider configuration.

## Paired verification

Use the matched app and instrumentation APKs on the API 35 device. Install verified `es→en` and `en→de`, then switch off Wi-Fi and cellular data and enable airplane mode. In `InlineTranslationDeviceTest`, run `originalStaysVisibleWhenOfflineTranslationIsEnabledAndTurnedOff` and `optingOutDiscardsARealReplyArrivingBeforeAcknowledgement` with `collieglotDirectionFixture=es-de-via-en`. Run `endpointBoundSessionsRejectCallsOnTheOtherVersion` to verify both sessions and their separate tokens. Remove each leg in turn and run `savedPivotBecomesUnavailableWhenALegIsRemoved` with `collieglotPivotRemoval=source` or `target`. Restore the other leg before the second removal test.

For an owner-supplied production pair, verify the client and provider signer and APK digests before installation. Android instrumentation must use the target app’s signer, so a device test of production-signed artifacts needs approved owner-supplied instrumentation or an approved synthetic conversation through the ordinary app.
