package org.thoughtcrime.securesms.crypto.storage;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.util.logging.Log;
import org.signal.libsignal.protocol.IdentityKey;
import org.signal.libsignal.protocol.SignalProtocolAddress;
import org.signal.libsignal.protocol.state.IdentityKeyStore;
import org.thoughtcrime.securesms.crypto.ReentrantSessionLock;
import org.thoughtcrime.securesms.crypto.storage.SignalIdentityKeyStore.SaveResult;
import org.thoughtcrime.securesms.database.IdentityTable;
import org.thoughtcrime.securesms.database.IdentityTable.VerifiedStatus;
import org.thoughtcrime.securesms.database.SQLiteDatabase;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.identity.IdentityRecordList;
import org.thoughtcrime.securesms.database.model.IdentityRecord;
import org.thoughtcrime.securesms.database.model.IdentityStoreRecord;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.keyvalue.SignalStore;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.recipients.RecipientIds;
import org.thoughtcrime.securesms.util.IdentityUtil;
import org.whispersystems.signalservice.api.SignalSessionLock;
import org.signal.core.models.ServiceId;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * We technically need a separate ACI and PNI identity store, but we want them both to share the same underlying data.
 * So this class represents the core store, and we can create multiple {@link SignalIdentityKeyStore} that use this same instance, changing only what each of
 * those reports as their own identity key.
 */
public class SignalBaseIdentityKeyStore {

  private static final String TAG = Log.tag(SignalBaseIdentityKeyStore.class);

  private static final int    TIMESTAMP_THRESHOLD_SECONDS = 5;

  private final Context       context;
  // Keep reads in the database's transaction view. Receive-side buffering is local to each batch.
  private final IdentityTable identityDatabase;

  public SignalBaseIdentityKeyStore(@NonNull Context context) {
    this(context, SignalDatabase.identities());
  }

  SignalBaseIdentityKeyStore(@NonNull Context context, @NonNull IdentityTable identityDatabase) {
    this.context          = context;
    this.identityDatabase = identityDatabase;
  }

  public int getLocalRegistrationId() {
    return SignalStore.account().getRegistrationId();
  }

  public IdentityKeyStore.IdentityChange saveIdentity(SignalProtocolAddress address, IdentityKey identityKey) {
    switch (saveIdentity(address, identityKey, false)) {
      case NEW, NO_CHANGE, NON_BLOCKING_APPROVAL_REQUIRED -> { return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED; }
      case UPDATE -> { return IdentityKeyStore.IdentityChange.REPLACED_EXISTING; }
    }
    throw new AssertionError("unhandled save result");
  }

  public @NonNull SaveResult saveIdentity(SignalProtocolAddress address, IdentityKey identityKey, boolean nonBlockingApproval) {
    try (SignalSessionLock.Lock unused = ReentrantSessionLock.INSTANCE.acquire()) {
      IdentityStoreRecord identityRecord   = identityDatabase.getIdentityStoreRecord(address.getName());
      RecipientId         recipientId      = RecipientIds.from(ServiceId.fromLibSignal(address.getServiceId()));

      if (identityRecord == null) {
        Log.i(TAG, "Saving new identity for " + address);
        saveIdentityRecord(address.getName(), recipientId, identityKey, VerifiedStatus.DEFAULT, true, System.currentTimeMillis(), nonBlockingApproval);
        return SaveResult.NEW;
      }

      boolean identityKeyChanged = !identityRecord.getIdentityKey().equals(identityKey);
      
      if (identityKeyChanged && Recipient.self().getId().equals(recipientId) && Objects.equals(SignalStore.account().getAci(), ServiceId.parseOrNull(address.getName()))) {
        Log.w(TAG, "Received different identity key for self, ignoring" + " | Existing: " + identityRecord.getIdentityKey().hashCode() + ", New: " + identityKey.hashCode());
      } else if (identityKeyChanged) {
        Log.i(TAG, "Replacing existing identity for " + address + " | Existing: " + identityRecord.getIdentityKey().hashCode() + ", New: " + identityKey.hashCode());
        VerifiedStatus verifiedStatus;

        if (identityRecord.getVerifiedStatus() == VerifiedStatus.VERIFIED ||
            identityRecord.getVerifiedStatus() == VerifiedStatus.UNVERIFIED)
        {
          verifiedStatus = VerifiedStatus.UNVERIFIED;
        } else {
          verifiedStatus = VerifiedStatus.DEFAULT;
        }

        saveIdentityRecord(address.getName(), recipientId, identityKey, verifiedStatus, false, System.currentTimeMillis(), nonBlockingApproval);
        IdentityUtil.markIdentityUpdate(context, recipientId);
        AppDependencies.getProtocolStore().aci().sessions().archiveSiblingSessions(address);
        SignalDatabase.senderKeyShared().deleteAllFor(recipientId);
        return SaveResult.UPDATE;
      }

      if (isNonBlockingApprovalRequired(identityRecord)) {
        Log.i(TAG, "Setting approval status for " + address);
        writeIdentity(() -> identityDatabase.setApproval(address.getName(), recipientId, nonBlockingApproval));
        return SaveResult.NON_BLOCKING_APPROVAL_REQUIRED;
      }

      return SaveResult.NO_CHANGE;
    }
  }

  public void saveIdentityWithoutSideEffects(@NonNull RecipientId recipientId,
                                             @NonNull ServiceId serviceId,
                                             IdentityKey identityKey,
                                             VerifiedStatus verifiedStatus,
                                             boolean firstUse,
                                             long timestamp,
                                             boolean nonBlockingApproval)
  {
    saveIdentityRecord(serviceId.toString(), recipientId, identityKey, verifiedStatus, firstUse, timestamp, nonBlockingApproval);
  }

  public boolean isTrustedIdentity(SignalProtocolAddress address, IdentityKey identityKey, IdentityKeyStore.Direction direction) {
    ServiceId serviceId = ServiceId.parseOrNull(address.getName(), false);
    boolean   isSelf    = (serviceId != null && (serviceId.equals(SignalStore.account().requireAci()) || serviceId.equals(SignalStore.account().getPni()))) ||
                          (SignalStore.account().getE164() != null && address.getName().equals(SignalStore.account().getE164()));

    if (isSelf) {
      return identityKey.equals(SignalStore.account().getAciIdentityKey().getPublicKey());
    }

    switch (direction) {
      case SENDING:
        return isTrustedForSending(identityKey, identityDatabase.getIdentityStoreRecord(address.getName()));
      case RECEIVING:
        return true;
      default:
        throw new AssertionError("Unknown direction: " + direction);
    }
  }

  public IdentityKey getIdentity(SignalProtocolAddress address) {
    IdentityStoreRecord record = identityDatabase.getIdentityStoreRecord(address.getName());
    return record != null ? record.getIdentityKey() : null;
  }

  public @NonNull Optional<IdentityRecord> getIdentityRecord(@NonNull RecipientId recipientId) {
    Recipient recipient = Recipient.resolved(recipientId);
    return getIdentityRecord(recipient);
  }

  public @NonNull Optional<IdentityRecord> getIdentityRecord(@NonNull Recipient recipient) {
    if (recipient.getHasServiceId()) {
      IdentityStoreRecord record = identityDatabase.getIdentityStoreRecord(recipient.requireServiceId().toString());
      return Optional.ofNullable(record).map(r -> r.toIdentityRecord(recipient.getId()));
    } else {
      if (recipient.isRegistered()) {
        Log.w(TAG, "[getIdentityRecord] No ServiceId for registered user " + recipient.getId(), new Throwable());
      } else {
        Log.d(TAG, "[getIdentityRecord] No ServiceId for unregistered user " + recipient.getId());
      }
      return Optional.empty();
    }
  }

  public @NonNull IdentityRecordList getIdentityRecords(@NonNull List<Recipient> recipients) {
    List<String> addressNames = recipients.stream()
                                          .filter(Recipient::getHasServiceId)
                                          .map(Recipient::requireServiceId)
                                          .map(ServiceId::toString)
                                          .collect(Collectors.toList());

    if (addressNames.isEmpty()) {
      return IdentityRecordList.EMPTY;
    }

    List<IdentityRecord> records = new ArrayList<>(recipients.size());

    for (Recipient recipient : recipients) {
      if (recipient.getHasServiceId()) {
        IdentityStoreRecord record = identityDatabase.getIdentityStoreRecord(recipient.requireServiceId().toString());

        if (record != null) {
          records.add(record.toIdentityRecord(recipient.getId()));
        }
      } else {
        if (recipient.isRegistered()) {
          Log.w(TAG, "[getIdentityRecords] No serviceId for registered user " + recipient.getId(), new Throwable());
        } else {
          Log.d(TAG, "[getIdentityRecords] No serviceId for unregistered user " + recipient.getId());
        }
      }
    }

    return new IdentityRecordList(records);
  }

  public void setApproval(@NonNull RecipientId recipientId, boolean nonBlockingApproval) {
    Recipient recipient = Recipient.resolved(recipientId);

    if (recipient.getHasServiceId()) {
      writeIdentity(() -> identityDatabase.setApproval(recipient.requireServiceId().toString(), recipientId, nonBlockingApproval));
    } else {
      Log.w(TAG, "[setApproval] No serviceId for " + recipient.getId(), new Throwable());
    }
  }

  public void setVerified(@NonNull RecipientId recipientId, IdentityKey identityKey, VerifiedStatus verifiedStatus) {
    Recipient recipient = Recipient.resolved(recipientId);

    if (recipient.getHasServiceId()) {
      writeIdentity(() -> identityDatabase.setVerified(recipient.requireServiceId().toString(), recipientId, identityKey, verifiedStatus));
    } else {
      Log.w(TAG, "[setVerified] No serviceId for " + recipient.getId(), new Throwable());
    }
  }

  public void delete(@NonNull String addressName) {
    writeIdentity(() -> identityDatabase.delete(addressName));
  }

  private boolean isTrustedForSending(@NonNull IdentityKey identityKey, @Nullable IdentityStoreRecord identityRecord) {
    if (identityRecord == null) {
      Log.w(TAG, "Nothing here, returning true...");
      return true;
    }

    if (!identityKey.equals(identityRecord.getIdentityKey())) {
      Log.w(TAG, "Identity keys don't match... service: ***" + (identityKey.hashCode() % 100) + " database: ***" + (identityRecord.getIdentityKey().hashCode() % 100));
      return false;
    }

    if (identityRecord.getVerifiedStatus() == VerifiedStatus.UNVERIFIED) {
      Log.w(TAG, "Needs unverified approval!");
      return false;
    }

    if (isNonBlockingApprovalRequired(identityRecord)) {
      Log.w(TAG, "Needs non-blocking approval!");
      return false;
    }

    return true;
  }

  private boolean isNonBlockingApprovalRequired(IdentityStoreRecord record) {
    return !record.getFirstUse()            &&
           !record.getNonblockingApproval() &&
           System.currentTimeMillis() - record.getTimestamp() < TimeUnit.SECONDS.toMillis(TIMESTAMP_THRESHOLD_SECONDS);
  }

  private void saveIdentityRecord(@NonNull String addressName,
                                  @NonNull RecipientId recipientId,
                                  @NonNull IdentityKey identityKey,
                                  @NonNull VerifiedStatus verifiedStatus,
                                  boolean firstUse,
                                  long timestamp,
                                  boolean nonBlockingApproval)
  {
    writeIdentity(() -> identityDatabase.saveIdentity(addressName, recipientId, identityKey, verifiedStatus, firstUse, timestamp, nonBlockingApproval));
  }

  private void writeIdentity(Runnable write) {
    SQLiteDatabase db = identityDatabase.getWritableDatabase();
    db.beginTransaction();
    try {
      write.run();
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }
}
