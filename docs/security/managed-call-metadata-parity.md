# Managed call metadata parity review

## Scope and provenance

This review covers the managed RingRTC metadata projections checked by
`tooling/ci/test_call_admission_schema.py`: era IDs, call-link key metadata, and the
opaque-call protobuf fields used by admission. The selected native input is RingRTC
`1c386d798525564b273bc300d84088de567b8b3f` in `build-inputs/native-lock.json`; the prior
reviewed pin was `bdbb0dd1b9f418850dfe1fa3cd4b1c2b1123436f`.

The older pin is the base of `tools/native/patches/ringrtc-2.74-attributed.mbox` in the
Collie release-engineering source. Its `src/rust/src/core/group_call.rs` hunks add proxy
plumbing and do not touch `RingId::from_era_id`. The patch does not change call-link key
or protobuf sources. The call-link and protobuf projections are therefore upstream-derived;
the schema's stricter admission and canonical-input rules are Collie-original controls.

## Source comparison

The compared RingRTC revisions were fetched directly from `signalapp/ringrtc` and inspected
at their pinned commit IDs: [prior pin](https://github.com/signalapp/ringrtc/tree/bdbb0dd1b9f418850dfe1fa3cd4b1c2b1123436f)
and [selected pin](https://github.com/signalapp/ringrtc/tree/1c386d798525564b273bc300d84088de567b8b3f).

| Managed projection | Exact native source and reviewed behavior | Comparison result |
| --- | --- | --- |
| `CallEraId` | [`group_call.rs:89-108`](https://github.com/signalapp/ringrtc/blob/1c386d798525564b273bc300d84088de567b8b3f/src/rust/src/core/group_call.rs#L89-L108); `RingId::from_era_id` parses a 16-byte radix-16 value as `u64`, maps zero to `-1`, casts the other values to signed `i64`, and otherwise uses the first 8 SHA-256 bytes as little-endian `i64`. | The implementation is identical at both pins. |
| `CallLinkKeyCodec` | [`root_key.rs`](https://github.com/signalapp/ringrtc/blob/1c386d798525564b273bc300d84088de567b8b3f/src/rust/src/lite/call_links/root_key.rs#L103-L414) and [`base16.rs`](https://github.com/signalapp/ringrtc/blob/1c386d798525564b273bc300d84088de567b8b3f/src/rust/src/lite/call_links/base16.rs#L7-L142); V0 is 16 bytes, V1 is 21 bytes with version mask `0x7f`, the 16-byte CRN rejects repeated nibble pairs, formats use the consonant alphabet and prescribed separators, and room IDs are HKDF-SHA256 with info `20230501-Signal-CallLinkRootKey-RoomId`. | Both source files are byte-for-byte unchanged between pins. The managed codec requires complete canonical formatted strings before dispatch; this is intentionally stricter than accepting a partially consumed string and does not broaden native acceptance. |
| `CollieCalling.proto` / `RingRtcOpaqueClassifier` | [`signaling.proto`](https://github.com/signalapp/ringrtc/blob/1c386d798525564b273bc300d84088de567b8b3f/protobuf/protobuf/signaling.proto#L79-L113) (`CallMessage`) and [`group_call.proto`](https://github.com/signalapp/ringrtc/blob/1c386d798525564b273bc300d84088de567b8b3f/protobuf/protobuf/group_call.proto#L19-L58) (`DeviceToDevice`): outer fields 1/2/3 are group-call, ring-intention, ring-response; group fields 1-6 are group ID, media key, heartbeat, leaving, reaction, remote-mute request. Nested field numbers and wire types are retained by the managed projection. | Relevant fields are unchanged. The only `signaling.proto` changes are unrelated: `H265 = 47` and reserving `ConnectionParametersV4` field 4. The classifier intentionally rejects unknown fields, mixed variants, malformed required fields, and group message variants that are RTP-only, then re-encodes accepted input before native dispatch. |

The exact source diff between the two pins was also checked for these files. The only
RingRTC change in `group_call.rs` was a `create_csd_observer(None)` call changing to
`create_csd_observer()`; the era-ID function was untouched. The two call-link files had
no diff. The two protobuf files only had the unrelated signaling changes listed above.

## Verification and limits

The focused host tests in `tooling/ci/test_call_admission_schema.py` check that each reviewed
projection names the selected lock pin. Kotlin unit tests cover era-ID vectors, call-link
key formats and derivation, and opaque decoder validation/normalization. Android
instrumentation tests compare era-ID and call-link behavior against the packaged native
RingRTC library; they require an API 35 device run and are not established by this source
comparison or host tests. No claim is made here about independently reproducing the
published RingRTC native binary from source.

This conclusion would be falsified by a difference in any listed field number, wire type,
era-ID branch, key validation/formatting rule, or room-ID derivation at the selected pin, or
by the patched 2.74 source changing one of those behaviors. The source diff and Collie patch
hunks were inspected for those paths; compiled native parity remains a separate runtime check.
