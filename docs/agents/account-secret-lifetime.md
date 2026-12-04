# Database secret lifetime

`DatabaseSecretLifetime` isolates a database secret's store, database-existence check, sealer and in-memory cache. The existing `DatabaseSecretProvider` remains the process-wide adapter for the legacy preference keys and Android keystore. A lifetime must be shared by callers of the same store so that its cache and initialization lock cover those callers.

This is a storage foundation, not account switching. The key-value database, application database initialization, job, log, megaphone and metrics databases, backup and avatar paths still use process-wide dependencies or the legacy provider. Blob storage is supplied through `AppDependencies.blobs` and `AppAttachmentSecretStore`. Recovery is wired into database helpers through `SqlCipherErrorHandler`, while recovery callbacks and surrounding database lifetimes also need account-aware ownership. These dependencies must be addressed before separate account lifetimes can be used end to end.
