# Requesting a linked phone wipe from Android

Proposal for [#572](https://github.com/0cwa/collieim-android/issues/572).
The primary requests a wipe. The owner approves it at Collie Pack. Queue it
before unlink so an offline phone can receive it afterwards. Ordinary **Unlink**
stays independent. This document changes no Android behavior, contract or pin.

## What exists

* Android's [device list](../app/src/main/java/org/thoughtcrime/securesms/linkdevice/LinkDeviceRepository.kt)
  exposes device ID, registration ID and nullable creation time. Removal takes
  only the device ID. No row identifies a recovery installation. In
  [encrypted-push/v4](../app/src/test/resources/colliesocket-encrypted-push-v4/README.md),
  `device_id` identifies the **bridge**. A receiver UUID proves no row match.
* The owner compares the phone's key fingerprint in Pack. Its desktop
  controller checks a typed confirmation and passphrase, signs locally and
  submits through private relay control. Pack's erase repeats until cancelled.
  [CollieSocket remote-control/v2](https://github.com/0cwa/colliesocket/tree/dc29be4ee6e872a8863a518b0b69e66231ab2c1b/contracts/remote-control/v2)
  also supports signed deadlines up to 24 hours. Android's
  [vectors](../app/src/test/resources/colliesocket-remote-control-v2/vectors.json)
  match the fixtures at Pack's CollieSocket pin.
* Beta's [RemoteErase](../app/src/main/java/im/molly/unifiedpush/recovery/RemoteErase.kt)
  has a separate UnifiedPush registration. It requests Android's
  `clearApplicationUserData()`, the same local operation as Account → Delete
  app data. This leaves external backups untouched.

## Proposed enrollment

Add a separate versioned contract for requests to Pack and admission to
CollieSocket. Preserve pairing/v1, encrypted-push/v4 and remote-control/v1–v2.
Start with two TrailBlazer Beta phones. Only setup needs both phones present.

1. **Pair the primary.** The owner approves an installation-bound request key
   for one account. Compare fingerprints in person and pin the controller key
   on Android. Use Pack's same-phone linking pattern for setup and requests.
   The owner opens a short private-network session with a fresh QR, pinned TLS
   and one-use challenges. Require signed proof of possession, distinct message
   types and strict size and time limits. Expose no signing or admin endpoint.
2. **Observe a fresh link.** The primary records a digest of the encrypted
   provisioning envelope it sent and the row returned for that link token by
   `waitForDeviceToBeLinked`. The secondary independently records the digest
   of the envelope it successfully decrypted and its assigned device and
   registration IDs. Keep no provisioning bytes or credentials. The digest
   only correlates the observations.
3. **Obtain the grant.** Require local authentication on the target and
   explicit consent to erase by this owner **even after unlink**. Complete v2
   fingerprint approval and receive confirmation for the current offer.
   In the setup session the target signs Pack's challenge, controller and
   requester keys, account, local link evidence, product, installation UUID,
   generation and consent with its v2 device key. Pack verifies against the
   independently approved key and compares the primary's signed observation.
4. **Bind exactly one row.** The primary verifies a unique match in a fresh
   authenticated list. Require the same account, device ID, registration ID
   and digest of the original creation ciphertext after successful decryption.
   Capture that digest before conversion to display fields. Pin the verified
   grant, requester and row together on the primary and Pack. Exclude self,
   primary, bridge, ambiguous and unproven rows. Never match by label, date,
   numeric ID alone or relay assertion. Older links retain ordinary unlink
   and their existing recovery options.

## Proposed request and delivery

1. **Confirm on Android.** Require a compatible live Pack session. Check
   account, primary role, unique fresh row, requester and approved grant before
   preview and after confirmation. Show the phone, installation suffix, scope,
   deadline (24 hours from preview), independent unlink and cancellation
   limits. Require fresh authentication and a separate destructive confirmation
   naming the phone.
2. **Authorize in Pack.** Verify the primary's signature over the challenge,
   random request UUID, full binding, erase action and fixed deadline. The
   owner checks the same details, types the installation suffix and unlocks
   the owner key with the passphrase. Immediately before signing, challenge
   Android for a fresh signed match of this request against the live list,
   serialized with account and unlink changes. Abort on dismissal, disconnect,
   timeout or changed state. Never resume approval in a background job.
3. **Queue once.** Pack rechecks its pinned grant and signs one bounded v2
   erase using the request UUID as command UUID. Only Pack holds the owner
   private key. In one transaction the relay verifies signature and deadline,
   checks account, keys, product, installation, generation and erase permission
   against the approved pairing, then queues the exact frame. Reject conflicting
   bytes or another pending erase. Retain consumed IDs through expiry.
4. **Recover a lost reply.** Pack saves the signed frame privately before
   submission. Query status by ID first. Retry only identical bytes after
   revalidation in the same live session. After session loss allow lookup
   only. Never sign again, revive cancelled work or extend the deadline.
5. **Keep unlink independent.** After durable admission, offer ordinary unlink
   separately and recheck the row first. Never block unlink on Pack or retry
   removal by recycled ID. Unlink before the final check aborts the request.
   Signal removal and relay admission cannot commit together. Either may win
   a later race. Report both outcomes separately.
6. **Deliver independently.** Use only the target's v2 subscription. Retry
   transient failures within the original lifetime. A gone address needs a
   signed refresh, possibly by manual import after unlink. Stop on provider
   acceptance or expiry. Keep status by ID in Pack after unlink. Report queued,
   address unavailable, accepted by provider, expired, failed, superseded,
   cancelled or unknown. Neither acceptance nor silence proves a wipe.

## Revocation and limits

* Cancel by command ID in Pack. Stop queued work and check cancellation before
  each send. A push in flight can still run through the deadline. Show
  `may_run_until` when available. A relay can withhold an authorized command.
* Removing a requester blocks new requests. Target revocation first invalidates
  local erase authority and pending retries, rotates the secret and generation,
  then informs Pack when possible. Retire affected bindings and queued work.
  Invalidate old authority before relink, restore or account replacement, even
  for the same account. Reinstall and key rotation require new proof. A signed
  address refresh with unchanged authority preserves the grant.
* The target verifies the owner's v2 signature. Only the trusted controller
  enforces requester policy. Protect keys, bindings and retry state, exclude
  them from backup and transfer, and purge terminal frames and expired sessions.
  Keep identities, endpoints, credentials, QR contents and payloads out of logs.

## Ship order and offline acceptance

1. Publish the separate contract and synthetic vectors in CollieSocket. Ship
   private conditional enqueue, deduplication, cancellation and status.
2. Pin it in Pack. Ship local enrollment, approval and signing. Negotiate
   support with the relay and refuse incompatible peers for this flow.
3. Pin the reviewed contract in Android. Gate setup, callbacks and execution
   with `CollieFlags.remoteRecovery`. Prove receiver revocation, replay safety
   and expiry across crashes before enabling any Linked devices action in Beta.
   Stable keeps ordinary unlink.

| Disposable fixture | Required outcome |
| --- | --- |
| Mismatched envelope, reused ID, wrong key or missing creation evidence | No binding or request |
| Old relay, no consent, wrong account, revoked grant or row swap during confirmation | No command, unlink still available |
| Lost reply, duplicate, restart or conflicting bytes | One authorization, same ID and deadline, conflicts refused |
| Offline target, queue, unlink, reconnect before expiry | Only the original installation reaches a fake app-data clear |
| Cancel before send, cancel in flight, provider success or expiry | No new sends after cancel, possible late execution disclosed, no success claim |
| Same-account relink, restore, clock rollback or failed durable write | No stale or unrecorded clear |

**Open prerequisite.** Verify that both provisioning paths expose identical
envelope bytes and that creation ciphertext is present and stable from link
completion through refresh. If either check fails, keep the action unavailable
until a reliable link identifier exists.
