# Android Auto and connected-device notification privacy

**Design proposal · TrailBlazer Beta · non-Play distribution**

Start with the notifications Collie already posts. A driver should be able to hear and reply to an eligible message without saying the app's name or handling the phone. Someone who excludes a conversation should understand exactly what can still appear on a phone, watch or dashboard.

Keep **Settings → Collie → Android Auto** as the agreed entry point. Share policy code with watches and assistants. A broader Connected devices settings section and the placement of watch controls are open product decisions. This document proposes no change to Stable.

## What can proceed independently

| Work | Can proceed now | What must wait |
|---|---|---|
| Notification privacy | Build a pure evaluator, a minimal redacted notification builder, and tests for summaries, reactions, old actions and reconnects. Exercise the current single-account path. | Concurrent publication, independent account teardown and cross-account summaries require an account owner for every event. |
| Android Auto | Implement the Beta settings, disclosures, projection detection and silent notification refresh. Enable controls only with their enforcement. Test the existing Telecom path separately. | No database unlock extension or new call routing until ownership and lock behavior are settled. |
| Watches | Test ordinary Wear OS bridging, replies and local-only suppression. Test compatible FLOSS bridges independently. | Separate watch controls need a placement decision. A standalone client needs its own design and device lifecycle. |
| Assistants | Preserve shortcut restrictions, specify app-name aliases and test draft-only behavior locally. | Publish aliases once an assistant consumes them. Account selection and shortcut cleanup must work before indexing more than one account. |
| Unlink and remote wipe | Test notification cancellation and action rejection against a simulated local revocation event. | The account lifecycle must define who authorizes and persists revocation, how a restarted process learns it and when work may resume. |

The first deliverable can ship for the existing single-account runtime once the checks below pass. Keep additional account activation out of scope. An ambiguous owner disables the affected action. Do not invent a second account registry, lock service or wipe protocol in the notification code.

## Questions for the account architecture review

Use one concrete case first. A driver has a notification from account A on the dashboard and watch. A voice reply is pending. Account B starts ringing. A locks, is removed or receives an authorized wipe request. The phone process restarts and the watch delivers the old action. Both accounts have the same local thread number.

| Decision for the shared design | Required behavior for connected devices |
|---|---|
| Who owns an event and its right to execute? | Bind notification IDs, action identity, shortcuts and call callbacks to the original account and event. Include an account lifetime and an unlock generation that cannot be reused after removal or relock. A foreground switch alone never retargets work. |
| Who can still read or reopen a locked account? | Revoke access before cleanup. A delayed worker, notification listener callback, shortcut refresh or Telecom callback cannot reopen A. Keep B's call and notifications working. Identify which process owns keys, caches, queued text and cancellation. |
| What happens to work already accepted? | Define the commit point for sends, read updates, receipts and call actions. Serialize revocation with that point. Reject stale work before commit and define recovery for already committed jobs without repeating a send. |
| Who owns settings and shared surfaces? | Device restrictions cap every account. Full disclosure needs separate consent for each account on that device. Never combine identities in a summary or reveal a locked account through counts, icons, call labels or shortcuts. |
| How does revocation survive restart? | The lifecycle owner must make pending removal or wipe visible before notification reconstruction or action dispatch. Decide how to handle unknown status while offline and how to resume cleanup after a crash. |

**Smallest distinguishing test.** Hold A's reply between validation and enqueue. Revoke A while B rings. Release the reply, restart, unlock A again if applicable, then deliver the same action twice. Inspect the actual send queue, read state, receipts, timers, notification tray and B's call. A stale action must cause no write, unlock or duplicate send. Repeat after removing and recreating A. A successful UI refresh alone proves none of these properties.

The notification layer consumes an authoritative local lifecycle decision. An urgent message, device rename, missing connection or authentication failure alone cannot establish wipe intent or delivery order. Once revocation is accepted locally, stop publication and reject pending actions before rebuilding notifications. Cancel affected notifications and remove affected shortcuts where possible. Do not acknowledge successful erasure based on notification removal. Remote delivery, proof of authorization and data deletion belong to the separate recovery design. No car, watch or assistant action can approve a wipe.

## Platform limits and distribution

- Collie declares notification support in [the automotive descriptor](../app/src/main/res/xml/automotive_app_desc.xml). Android Auto's [notification messaging contract](https://developer.android.com/training/cars/communication/notification-messaging) uses MessagingStyle with reply and mark-as-read actions. Tapping the notification can trigger the read action. A generic or sender-only notification may never appear on the dashboard. Never add a dummy action to force visibility.
- Google's [real-vehicle testing guidance](https://developer.android.com/training/cars/testing) includes messaging notifications in the **Unknown sources** developer option and excludes Android for Cars App Library apps. Treat this as a testing option, with no promise of delivery for every installer or head unit. Explain setup while parked. Avoid blanket battery exemptions.
- **Defer the dashboard browser and companion APK.** Moving CarAppService to another package leaves the installer restriction in place and adds a path for decrypted data. No real-car probe is planned or required for notification work. Keep the template descriptor, service and Car App Library dependencies out of this phase. Revisit only with a supported distribution route. Then check [templated messaging requirements](https://developer.android.com/training/cars/communication/templated-messaging), host validation, shortcut compatibility, bounded lists, locked rebind and notification parity.
- [Wear OS bridging](https://developer.android.com/training/wearables/notifications/bridger) can mirror phone notifications without a watch APK. Collie already builds wearable actions. Use local-only for excluded notifications and their summaries when watch suppression is requested. This affects other bridges too. Third-party listeners may implement different rules. Verify each supported bridge and avoid promising independent watch content from a single shared notification.
- Keep ordinary messaging functional without Android Auto, Google services, a watch or network access to an assistant. Add no proprietary SDK, cloud shortcut indexing, telemetry or automatic model downloads. Check the resolved firebaseFree dependency graph and merged manifests. Review [F-Droid inclusion rules](https://f-droid.org/docs/Inclusion_Policy/) and [Anti-Features](https://f-droid.org/docs/Anti-Features/) on the actual build before making distribution claims.

## Settings and user disclosures

Show this explanation before opt-in and keep it available on the settings screen.

> Android Auto and connected devices may receive names and message text from your phone's notifications. People in the car may hear your messages or dictate a reply. Your voice service may process or save requests according to its settings. Tapping a message or replying can mark it read, send receipts and start disappearing-message timers.
>
> Hiding details during a drive also changes phone and watch notifications. Devices may already have received earlier messages. Collie cannot recall those copies. Call information is controlled separately.

Link to [Google's voice activity controls](https://support.google.com/accounts/answer/6030020) where relevant. Avoid claims about a particular vehicle's storage, cloud processing or deletion without evidence. Distinguish notification access, voice processing, Telecom and Bluetooth contact sharing. Turning off message display does not revoke Android Auto's system notification access or remove paired contacts.

### Proposed defaults

- **While connected** offers one choice instead of two overlapping Off switches. Default to **Hide details** (generic notification). **Sender only** allows a sender or group name without preview or actions. **Name and message** permits eligible messages and actions only while unlocked, within global Notification Privacy. Explain the change to existing Beta users who previously received full notifications. Disabling voice replies may also remove the dashboard entry.
- **Sensitive content** excludes disappearing messages, view-once media, archived or hidden chats, unaccepted requests and voice-note transcripts by default. Check both the current chat timer and the message's own expiry, including older messages after a timer changes. Check local ephemeral events, quoted originals, reactions and mixed histories. Ordinary retention settings alone do not classify a message as disappearing. Never expand a transcript or attachment into a preview automatically.
- **Always withhold excluded content** applies before every post, even when disconnected. Offer this separately, initially off because it changes phone and watch behavior all day. Recommend it when timing on connection matters. Existing copies remain outside Collie's control.
- **Normal locking** stays in effect. Never prompt for phone interaction while driving. If a future dashboard surface needs a locked state, show only “Collie is locked.” Do not read SignalStore in a locked process. USB Lock, manual lock and recovery always take precedence.
- **Calls** explains that Telecom may receive names and numbers separately under global privacy and [call settings](CALL-PERMISSIONS.md). Test Bluetooth-only calls too. Message settings cannot guarantee caller anonymity.
- **Ownership** keeps device restrictions local to the installation and consent specific to the account on this installation. A new account or restored device starts without full disclosure. Register each preference with the correct owner, v2_backup = false, device_export = false and a reason in [settings-backup.toml](../tooling/settings-backup.toml). Follow [backup rules](agents/backups.md). Never persist a live connection or unlock grant as a preference.

A bounded extension authorized before driving remains an option for separate security review. It would need a fixed deadline that cannot renew on reconnect, coverage of both inactivity and screen-off timers, and immediate cancellation on revocation. Defer session-based lock suspension. Projection detection alone never grants access.

## Implementation and failure behavior

### Decide exposure before posting

Use a pure function over current account eligibility, device restrictions, global privacy, both locks, projection state, conversation state and individual messages. Return separate decisions for visible fields, bridging, read and reply. Apply the most restrictive applicable rule. Preserve existing mute, profile, block, request, group membership and announcement permissions. A read-only conversation need not be eligible for reply.

In [NotificationFactory](../app/src/main/java/org/thoughtcrime/securesms/notifications/v2/NotificationFactory.kt), evaluate before building conversation and summary notifications. Start reduced notifications from an empty builder. Check public versions, ticker, extras, history, icons, people, shortcuts, bubbles, channel labels, wearable and invisible actions. Filter summary counts, sender and action targets together. Audit failure and bubble paths separately. Preserve channel mute and alert choices. Never let a summary action affect an excluded thread.

Treat projection as connected, disconnected, unavailable or indeterminate. An absent host on a FLOSS phone leaves ordinary notifications alone. A failed query for a present host must not promote exposure. Apply the restrictive policy until resolved. Verify provider identity before relying on its state, bound worker queries and ignore stale results. Test certificate changes and provider failure. Android Auto can receive a notification before a connection change reaches Collie. Only withholding fields before the original post avoids that race.

Refresh on connection, lock, consent, profile and exclusion changes even with zero new messages. Include effective policy in DefaultMessageNotifier's configuration comparison. Replace or cancel stale posts silently, without replaying old messages as new arrivals. Do not assume cancellation clears a remote cache.

### Check actions again at execution

[NotificationConversation](../app/src/main/java/org/thoughtcrime/securesms/notifications/v2/NotificationConversation.kt) creates pending intents. [ExportedBroadcastReceiver](../app/src/main/java/org/thoughtcrime/securesms/service/ExportedBroadcastReceiver.java) checks the passphrase at receipt. [RemoteReplyReceiver](../app/src/main/java/org/thoughtcrime/securesms/notifications/RemoteReplyReceiver.java) sends asynchronously and marks the thread read. [MarkReadReceiver](../app/src/main/java/org/thoughtcrime/securesms/notifications/MarkReadReceiver.java) also processes linked-device updates, receipts and expiration.

- Use explicit intents and distinct action identities. Keep mutable input limited to replies. Carry an opaque reference to the original allowed event set. Never infer caller identity from dictated speech or assume a shared notification action came from a particular device.
- Recheck ownership, freshness, locks including biometric screen lock, current consent and action-specific eligibility on receipt and immediately before mutation. Reject expired, duplicated or ambiguous actions without opening the account. Invalidate actions when the policy tightens. Use the existing single-account lifecycle until shared ownership exists.
- Bound reads to eligible messages actually offered. A later arrival or an excluded message in the same thread must remain unread with timers untouched. If the storage operation cannot express that subset, omit the unsafe action and accept reduced dashboard availability. Test reply's implicit read and summary actions too.
- Keep sensitive content out of logs and persistent action metadata. A revoked action must not reappear after reconnect or process restart.

### Assistants and shortcuts

Preserve ConversationUtil and ConversationShortcutUpdateJob's suppression and cleanup of dynamic shortcuts when a passphrase is configured. Without a passphrase, apply exclusions before publishing and remove stale entries. A new voice command opens a draft for confirmation while parked. Never auto-send from an exported command. Ordinary notification replies remain a distinct path.

A future FLOSS assistant can read optional app-name metadata for “Collie”, “Kali”, “Cali” and “Callie”. Match only in the app-name position, never as recipient aliases. Test ambiguous contacts and simultaneous Stable and TrailBlazer installs. Do not assume Google or another assistant consumes custom metadata.

## Delivery and verification

1. **Policy and action tests first.** Cover mixed allowed and excluded messages, newer arrivals, reactions, changed permissions, summary actions and stale replies. Inspect the posted notification object and database side effects. Include delayed and duplicate callbacks after lock, reboot, process death and simulated revocation.
2. **Beta integration.** Register the android-auto feature in [layers.toml](../tooling/layers.toml) with edition beta and flag androidAuto when implementing. Gate UI and runtime with CollieFlags.androidAuto. Keep new manifest declarations in the Beta overlay. Use the existing Collie settings entry and feature/app-settings. Verify backup registration, Stable isolation and dependency checks in preflight.
3. **Runtime evidence.** Capture API 35 settings states in light, dark and Pure Black. Run both edition smoke suites. With synthetic messages, exercise Desktop Head Unit playback, replies, tap-to-read, wired USB Lock, wireless reconnect, missing host, permission loss and simultaneous watch use. Verify no duplicate alert or restored action on disconnect. Record unsupported cases explicitly. Emulator results cannot establish real-car availability.
4. **Before multi-account enablement.** Run the overlapping-ID test above with real account owners, cold starts, pending removal, a still-ringing second account and independent cancellation. Keep this gate separate from single-account notification work.
