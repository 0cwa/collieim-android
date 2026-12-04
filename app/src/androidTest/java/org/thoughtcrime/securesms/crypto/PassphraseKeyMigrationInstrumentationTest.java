package org.thoughtcrime.securesms.crypto;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Xml;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.signal.core.util.Base64;
import org.signal.core.util.crypto.KeyStoreHelper;
import org.signal.core.util.Util;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

@RunWith(AndroidJUnit4.class)
public final class PassphraseKeyMigrationInstrumentationTest {

  private static final String PREFERENCES = "MasterKeys";
  private static final String RETIRE_ALIASES = "keystore_aliases_to_retire";
  private static final String UNLOCKED_REQUIRED = "keystore_unlocked_device_required";
  private static final char[] PASSPHRASE = "migration fixture passphrase".toCharArray();
  private static final byte[] ENCRYPTION_SECRET = new byte[32];
  private static final byte[] MAC_SECRET = new byte[32];

  static {
    Arrays.fill(ENCRYPTION_SECRET, (byte) 0x31);
    Arrays.fill(MAC_SECRET, (byte) 0x72);
  }

  private Context context;
  private Context appContext;
  private SharedPreferences preferences;
  private String preferenceName;
  private final Set<String> aliases = new HashSet<>();
  private final Set<String> extraPreferenceNames = new HashSet<>();

  @Before
  public void setUp() {
    Assume.assumeTrue("The migration contract is API 35+", Build.VERSION.SDK_INT >= 35);
    preferenceName = "MasterKeys-passphrase-migration-test-" + UUID.randomUUID();
    appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    context = new ContextWrapper(appContext) {
      @Override
      public SharedPreferences getSharedPreferences(String name, int mode) {
        return super.getSharedPreferences(PREFERENCES.equals(name) ? preferenceName : name, mode);
      }
    };
    preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    preferences.edit().clear().commit();
  }

  @After
  public void tearDown() {
    if (preferences == null) {
      return;
    }
    String activeAlias = preferences.getString("keystore_alias", null);
    Set<String> pendingAliases = preferences.getStringSet(RETIRE_ALIASES, null);
    if (activeAlias != null) {
      aliases.add(activeAlias);
    }
    if (pendingAliases != null) {
      aliases.addAll(pendingAliases);
    }
    preferences.edit().clear().commit();
    for (String alias : aliases) {
      KeyStoreHelper.deleteKeyStoreEntry(alias);
    }
    for (String name : extraPreferenceNames) {
      SharedPreferences extraPreferences = appContext.getSharedPreferences(name, Context.MODE_PRIVATE);
      String extraActiveAlias = extraPreferences.getString("keystore_alias", null);
      Set<String> extraPendingAliases = extraPreferences.getStringSet(RETIRE_ALIASES, null);
      if (extraActiveAlias != null) {
        KeyStoreHelper.deleteKeyStoreEntry(extraActiveAlias);
      }
      if (extraPendingAliases != null) {
        for (String alias : extraPendingAliases) {
          KeyStoreHelper.deleteKeyStoreEntry(alias);
        }
      }
      extraPreferences.edit().clear().commit();
      File file = persistedPreferencesFile(name);
      file.delete();
      new File(file.getPath() + ".bak").delete();
      new File(file.getPath() + ".new").delete();
    }
  }

  @Test
  public void correctExplicitUnlockMigratesLegacyWrapperAndPreservesSecret() throws Exception {
    Fixture fixture = installFixture(false);

    MasterSecret migrated = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, migrated.getEncryptionKey().getEncoded());
      assertArrayEquals(MAC_SECRET, migrated.getMacKey().getEncoded());
      assertNotEquals(fixture.alias, preferences.getString("keystore_alias", null));
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertFalse(preferences.contains(RETIRE_ALIASES));
      assertFalse(keyExists(fixture.alias));

      MasterSecret afterRestart = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
      try {
        assertArrayEquals(ENCRYPTION_SECRET, afterRestart.getEncryptionKey().getEncoded());
        assertArrayEquals(MAC_SECRET, afterRestart.getMacKey().getEncoded());
      } finally {
        afterRestart.destroy();
      }
    } finally {
      migrated.destroy();
    }
  }

  @Test
  public void freshSetupAndPassphraseChangeUseRestrictedKeysAndPreserveSecret() throws Exception {
    char[] newPassphrase = "changed fixture passphrase".toCharArray();
    byte[] expectedEncryption = null;
    byte[] expectedMac = null;
    MasterSecret initial = null;

    try {
      initial = MasterSecretUtil.generateMasterSecret(context, PASSPHRASE.clone());
      expectedEncryption = initial.getEncryptionKey().getEncoded().clone();
      expectedMac = initial.getMacKey().getEncoded().clone();

      String initialAlias = preferences.getString("keystore_alias", null);
      if (initialAlias != null) {
        aliases.add(initialAlias);
      }
      assertTrue(initialAlias != null && !initialAlias.isEmpty());
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));

      MasterSecretUtil.changeMasterSecretPassphrase(context, initial, newPassphrase);

      String changedAlias = preferences.getString("keystore_alias", null);
      if (changedAlias != null) {
        aliases.add(changedAlias);
      }
      assertTrue(changedAlias != null && !changedAlias.isEmpty());
      assertNotEquals(initialAlias, changedAlias);
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertFalse(preferences.contains(RETIRE_ALIASES));
      assertFalse(keyExists(initialAlias));

      MasterSecret afterChange = MasterSecretUtil.getMasterSecret(context, newPassphrase.clone());
      try {
        assertArrayEquals(expectedEncryption, afterChange.getEncryptionKey().getEncoded());
        assertArrayEquals(expectedMac, afterChange.getMacKey().getEncoded());
      } finally {
        afterChange.destroy();
      }

      assertThrows(InvalidPassphraseException.class,
                   () -> MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone()));
    } finally {
      Arrays.fill(newPassphrase, (char) 0);
      if (expectedEncryption != null) {
        Arrays.fill(expectedEncryption, (byte) 0);
      }
      if (expectedMac != null) {
        Arrays.fill(expectedMac, (byte) 0);
      }
      if (initial != null) {
        initial.destroy();
      }
    }
  }

  @Test
  public void noPassphraseSetupDoesNotCreateOrRequireARestrictedKey() throws Exception {
    String previousAlias = newAlias();
    aliases.add(previousAlias);
    KeyStoreHelper.createKeyStoreEntryHmac(previousAlias, false, false);
    preferences.edit().putString("keystore_alias", previousAlias).commit();

    char[] noPassphrase = MasterSecretUtil.getUnencryptedPassphrase();
    char[] noPassphraseForSetup = noPassphrase.clone();
    MasterSecret generated;
    try {
      generated = MasterSecretUtil.generateMasterSecret(context, noPassphraseForSetup);
    } finally {
      Arrays.fill(noPassphraseForSetup, (char) 0);
    }
    try {
      byte[] encryption = generated.getEncryptionKey().getEncoded().clone();
      byte[] mac = generated.getMacKey().getEncoded().clone();
      try {
        assertFalse(preferences.getBoolean("keystore_initialized", false));
        assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
        assertFalse(preferences.contains("keystore_alias"));
        assertFalse(keyExists(previousAlias));

        MasterSecret afterRestart = MasterSecretUtil.getMasterSecret(context, noPassphrase.clone());
        try {
          assertArrayEquals(encryption, afterRestart.getEncryptionKey().getEncoded());
          assertArrayEquals(mac, afterRestart.getMacKey().getEncoded());
        } finally {
          afterRestart.destroy();
        }
      } finally {
        Arrays.fill(encryption, (byte) 0);
        Arrays.fill(mac, (byte) 0);
      }
    } finally {
      Arrays.fill(noPassphrase, (char) 0);
      generated.destroy();
    }
  }

  @Test
  public void cancellationAfterReplacementDerivationKeepsLegacyWrapperUsable() throws Exception {
    Fixture fixture = installFixture(false);
    String originalWrapper = preferences.getString("master_secret", null);
    AtomicReference<PassphraseAttempt> attemptReference = new AtomicReference<>();
    PassphraseAttempt attempt = new PassphraseAttempt(() -> attemptReference.get().cancel(), null);
    attemptReference.set(attempt);

    assertThrows(CancellationException.class,
                 () -> MasterSecretUtil.getMasterSecret(context,
                                                       PASSPHRASE.clone(),
                                                       attempt));

    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
    Set<String> stagedAliases = preferences.getStringSet(RETIRE_ALIASES, null);
    assertTrue(stagedAliases != null && stagedAliases.size() == 1);
    assertFalse(keyExists(stagedAliases.iterator().next()));
  }

  @Test
  public void cancellationAfterSwitchDecisionKeepsDurableSwitchButReturnsNoSecret() throws Exception {
    Fixture fixture = installFixture(false);
    AtomicReference<PassphraseAttempt> attemptReference = new AtomicReference<>();
    PassphraseAttempt attempt = new PassphraseAttempt(null, () -> attemptReference.get().cancel());
    attemptReference.set(attempt);

    assertThrows(CancellationException.class,
                 () -> MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone(), attempt));

    String activeAlias = preferences.getString("keystore_alias", null);
    assertNotEquals(fixture.alias, activeAlias);
    assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(activeAlias));
    assertFalse(keyExists(fixture.alias));
    assertTrue(attempt.isCancelled());
  }

  @Test
  public void cancellationAndDurableSwitchDecisionHaveOneLinearizationWinner() throws Exception {
    for (int i = 0; i < 50; i++) {
      PassphraseAttempt attempt = new PassphraseAttempt();
      CountDownLatch start = new CountDownLatch(1);
      CountDownLatch finished = new CountDownLatch(2);
      AtomicBoolean cancellationWon = new AtomicBoolean();
      AtomicBoolean switchWon = new AtomicBoolean();

      new Thread(() -> {
        await(start);
        cancellationWon.set(attempt.cancel());
        finished.countDown();
      }).start();
      new Thread(() -> {
        await(start);
        switchWon.set(attempt.authorizeDurableSwitch());
        finished.countDown();
      }).start();

      start.countDown();
      assertTrue("Attempt decision threads did not finish", finished.await(10, TimeUnit.SECONDS));
      assertNotEquals("Exactly one operation must win the switch decision", cancellationWon.get(), switchWon.get());
      assertTrue("Both paths leave the attempt stale after the race", attempt.isCancelled());
    }
  }

  @Test
  public void changeFailureDoesNotMigrateOrRetireLegacyWrapper() throws Exception {
    Fixture fixture = installFixture(false);
    String originalWrapper = preferences.getString("master_secret", null);
    AtomicInteger commitCount = new AtomicInteger();
    SharedPreferences failingPreferences = interceptCommits(preferences,
                                                            setOf(2),
                                                            new HashSet<>(),
                                                            commitCount);
    Context failingContext = contextWithPreferences(failingPreferences);

    assertThrows(PassphraseStorageException.class,
                 () -> MasterSecretUtil.changeMasterSecretPassphrase(failingContext,
                                                                    PASSPHRASE.clone(),
                                                                    "new change passphrase".toCharArray()));

    assertEquals(3, commitCount.get()); // candidate staging, failed switch, durable restore
    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
    assertEquals(fixture.alias, readPersistedPreferenceString("keystore_alias"));
    Set<String> stagedAliases = preferences.getStringSet(RETIRE_ALIASES, null);
    assertTrue(stagedAliases != null && stagedAliases.size() == 1);
    assertTrue(keyExists(stagedAliases.iterator().next()));
  }

  @Test
  public void noHmacUpgradeRemainsExplicitUnlockOnlyAndChangeUsesOneSwitch() throws Exception {
    installNoHmacFixture();
    AtomicInteger commitCount = new AtomicInteger();
    Context countedContext = contextWithPreferences(interceptCommits(preferences,
                                                                      new HashSet<>(),
                                                                      new HashSet<>(),
                                                                      commitCount));

    MasterSecret changed = MasterSecretUtil.changeMasterSecretPassphrase(countedContext,
                                                                        PASSPHRASE.clone(),
                                                                        "single passphrase switch".toCharArray());
    try {
      assertEquals(3, commitCount.get()); // stage, wrapper switch, best-effort retirement of the legacy alias
      assertTrue(preferences.getBoolean("keystore_initialized", false));
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      aliases.add(preferences.getString("keystore_alias", null));
      assertArrayEquals(ENCRYPTION_SECRET, changed.getEncryptionKey().getEncoded());
      assertArrayEquals(MAC_SECRET, changed.getMacKey().getEncoded());
    } finally {
      changed.destroy();
    }
  }

  @Test
  public void explicitUnlockStillUpgradesLegacyNoHmacWrapper() throws Exception {
    installNoHmacFixture();
    AtomicInteger commitCount = new AtomicInteger();
    Context countedContext = contextWithPreferences(interceptCommits(preferences,
                                                                      new HashSet<>(),
                                                                      new HashSet<>(),
                                                                      commitCount));

    MasterSecret unlocked = MasterSecretUtil.getMasterSecret(countedContext, PASSPHRASE.clone());
    try {
      assertEquals(3, commitCount.get());
      String alias = preferences.getString("keystore_alias", null);
      aliases.add(alias);
      assertTrue(preferences.getBoolean("keystore_initialized", false));
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertArrayEquals(ENCRYPTION_SECRET, unlocked.getEncryptionKey().getEncoded());
      assertArrayEquals(MAC_SECRET, unlocked.getMacKey().getEncoded());
    } finally {
      unlocked.destroy();
    }
  }

  @Test
  public void failedCommitRestoresOldWrapperDurablyAndLeavesCandidateForReconciliation() throws Exception {
    Fixture fixture = installFixture(false);
    String originalWrapper = preferences.getString("master_secret", null);
    AtomicInteger commitCount = new AtomicInteger();
    SharedPreferences failingPreferences = interceptCommits(preferences,
                                                            setOf(2),
                                                            new HashSet<>(),
                                                            commitCount);

    assertThrows(PassphraseStorageException.class,
                 () -> MasterSecretUtil.getMasterSecret(contextWithPreferences(failingPreferences),
                                                       PASSPHRASE.clone()));

    assertEquals(3, commitCount.get());
    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
    assertEquals(fixture.alias, readPersistedPreferenceString("keystore_alias"));
    Set<String> pending = readPersistedPreferenceStringSet(RETIRE_ALIASES);
    assertEquals(1, pending.size());
    assertTrue(keyExists(pending.iterator().next()));

    MasterSecret recovered = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, recovered.getEncryptionKey().getEncoded());
      assertFalse(preferences.contains(RETIRE_ALIASES));
    } finally {
      recovered.destroy();
    }
  }

  @Test
  public void uncertainCommitReconcilesDurableSwitchedStateOnNextUnlock() throws Exception {
    Fixture fixture = installFixture(false);
    AtomicInteger commitCount = new AtomicInteger();
    SharedPreferences ambiguousPreferences = interceptCommits(preferences,
                                                              setOf(2),
                                                              setOf(3),
                                                              commitCount);
    Context ambiguousContext = contextWithPreferences(ambiguousPreferences);

    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(ambiguousContext,
                                                       PASSPHRASE.clone()));

    assertEquals(3, commitCount.get());
    String switchedAlias = readPersistedPreferenceString("keystore_alias");
    assertNotEquals(fixture.alias, switchedAlias);
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(switchedAlias));

    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(ambiguousContext, PASSPHRASE.clone()));
    assertEquals("Same-process retry must stop before another commit", 3, commitCount.get());
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(switchedAlias));

    SharedPreferences restartedPreferences = restartPreferencesFromXml(readPersistedPreferences());
    MasterSecret recovered = MasterSecretUtil.getMasterSecret(contextWithPreferences(restartedPreferences),
                                                              PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, recovered.getEncryptionKey().getEncoded());
      assertFalse(keyExists(fixture.alias));
      assertFalse(restartedPreferences.contains(RETIRE_ALIASES));
    } finally {
      recovered.destroy();
    }
  }

  @Test
  public void uncertainCommitReconcilesDurableOldStateOnNextUnlock() throws Exception {
    Fixture fixture = installFixture(false);
    AtomicInteger commitCount = new AtomicInteger();
    SharedPreferences ambiguousPreferences = interceptCommits(preferences,
                                                              new HashSet<>(),
                                                              setOf(2, 3),
                                                              commitCount);

    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(contextWithPreferences(ambiguousPreferences),
                                                       PASSPHRASE.clone()));

    assertEquals(3, commitCount.get());
    assertEquals(fixture.alias, readPersistedPreferenceString("keystore_alias"));
    Set<String> staged = readPersistedPreferenceStringSet(RETIRE_ALIASES);
    assertEquals(1, staged.size());
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(staged.iterator().next()));

    Context ambiguousContext = contextWithPreferences(ambiguousPreferences);
    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(ambiguousContext, PASSPHRASE.clone()));
    assertEquals(3, commitCount.get());
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(staged.iterator().next()));

    SharedPreferences restartedPreferences = restartPreferencesFromXml(readPersistedPreferences());
    MasterSecret recovered = MasterSecretUtil.getMasterSecret(contextWithPreferences(restartedPreferences),
                                                              PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, recovered.getEncryptionKey().getEncoded());
      assertTrue(restartedPreferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertFalse(restartedPreferences.contains(RETIRE_ALIASES));
      assertFalse(keyExists(fixture.alias));
    } finally {
      recovered.destroy();
    }
  }

  @Test
  public void ambiguousRollbackCannotRetireCandidateUntilRestartLoadsDurableWrapper() throws Exception {
    Fixture fixture = installFixture(false);
    AtomicInteger commitCount = new AtomicInteger();
    AtomicReference<byte[]> switchedPreferencesXml = new AtomicReference<>();
    AtomicReference<String> switchedAlias = new AtomicReference<>();
    SharedPreferences ambiguousPreferences = interceptCommits(preferences,
                                                              setOf(2, 3),
                                                              new HashSet<>(),
                                                              commitCount,
                                                              ordinal -> {
                                                                if (ordinal == 2) {
                                                                  switchedAlias.set(preferences.getString("keystore_alias", null));
                                                                  switchedPreferencesXml.set(readPersistedPreferences());
                                                                } else if (ordinal == 3) {
                                                                  writePersistedPreferences(switchedPreferencesXml.get());
                                                                }
                                                              });
    Context ambiguousContext = contextWithPreferences(ambiguousPreferences);

    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(ambiguousContext, PASSPHRASE.clone()));

    assertEquals(3, commitCount.get());
    assertNotEquals(fixture.alias, switchedAlias.get());
    assertEquals("In-memory rollback restored the previous wrapper", fixture.alias,
                 preferences.getString("keystore_alias", null));
    assertEquals("Disk retains the candidate wrapper", switchedAlias.get(),
                 readPersistedPreferenceString("keystore_alias"));
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(switchedAlias.get()));

    assertThrows(PassphrasePersistenceUncertainException.class,
                 () -> MasterSecretUtil.getMasterSecret(ambiguousContext, PASSPHRASE.clone()));
    assertEquals("Same-process retry must not commit or retire either alias", 3, commitCount.get());
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(switchedAlias.get()));

    MasterSecret replacementSecret = new MasterSecret(ENCRYPTION_SECRET.clone(), MAC_SECRET.clone());
    try {
      assertThrows(PassphrasePersistenceUncertainException.class,
                   () -> MasterSecretUtil.changeMasterSecretPassphrase(ambiguousContext,
                                                                       replacementSecret,
                                                                       "blocked change passphrase".toCharArray()));
    } finally {
      replacementSecret.destroy();
    }
    assertEquals("Same-process passphrase change must not write", 3, commitCount.get());
    assertTrue(keyExists(fixture.alias));
    assertTrue(keyExists(switchedAlias.get()));

    SharedPreferences restartedPreferences = restartPreferencesFromXml(switchedPreferencesXml.get());
    assertEquals(switchedAlias.get(), restartedPreferences.getString("keystore_alias", null));
    MasterSecret recovered = MasterSecretUtil.getMasterSecret(contextWithPreferences(restartedPreferences),
                                                              PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, recovered.getEncryptionKey().getEncoded());
      assertArrayEquals(MAC_SECRET, recovered.getMacKey().getEncoded());
      assertEquals(switchedAlias.get(), restartedPreferences.getString("keystore_alias", null));
      assertFalse(keyExists(fixture.alias));
    } finally {
      recovered.destroy();
    }
  }

  @Test
  public void malformedRetirementSetCannotDeleteActiveAlias() throws Exception {
    Fixture fixture = installFixture(true);
    preferences.edit().putStringSet(RETIRE_ALIASES, new HashSet<>(Arrays.asList(fixture.alias))).commit();

    MasterSecret result = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, result.getEncryptionKey().getEncoded());
      assertTrue(keyExists(fixture.alias));
      assertFalse(preferences.contains(RETIRE_ALIASES));
    } finally {
      result.destroy();
    }
  }

  @Test
  public void retirementFailureCannotTurnSuccessfulUnlockIntoFailure() throws Exception {
    Fixture fixture = installFixture(false);
    AtomicInteger commitCount = new AtomicInteger();
    SharedPreferences failingCleanup = interceptCommits(preferences,
                                                        new HashSet<>(),
                                                        setOf(3),
                                                        commitCount);

    MasterSecret migrated = MasterSecretUtil.getMasterSecret(contextWithPreferences(failingCleanup),
                                                             PASSPHRASE.clone());
    try {
      String activeAlias = preferences.getString("keystore_alias", null);
      assertNotEquals(fixture.alias, activeAlias);
      assertArrayEquals(ENCRYPTION_SECRET, migrated.getEncryptionKey().getEncoded());
      assertTrue(keyExists(activeAlias));
      assertTrue(preferences.contains(RETIRE_ALIASES));
    } finally {
      migrated.destroy();
    }
  }

  @Test
  public void restartAfterDurableSwitchRetriesAliasRetirement() throws Exception {
    String oldAlias = newAlias();
    String newAlias = newAlias();
    Fixture fixture = installFixtureForAlias(newAlias, true);
    KeyStoreHelper.createKeyStoreEntryHmac(oldAlias, false, false);
    aliases.add(oldAlias);
    preferences.edit()
        .putString("keystore_alias", fixture.alias)
        .putBoolean("keystore_initialized", true)
        .putBoolean(UNLOCKED_REQUIRED, true)
        .putStringSet(RETIRE_ALIASES, new HashSet<>(Arrays.asList(oldAlias)))
        .commit();

    MasterSecret result = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, result.getEncryptionKey().getEncoded());
      assertFalse(keyExists(oldAlias));
      assertFalse(preferences.contains(RETIRE_ALIASES));
    } finally {
      result.destroy();
    }
  }

  @Test
  public void wrongPassphraseDoesNotSwitchWrapper() throws Exception {
    Fixture fixture = installFixture(false);
    String originalWrapper = preferences.getString("master_secret", null);

    assertThrows(InvalidPassphraseException.class,
                 () -> MasterSecretUtil.getMasterSecret(context, "wrong passphrase".toCharArray()));

    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
  }

  @Test
  public void missingLegacyKeyIsNotReportedAsWrongPassphrase() throws Exception {
    Fixture fixture = installFixture(false);
    KeyStoreHelper.deleteKeyStoreEntry(fixture.alias);

    assertThrows(UnrecoverableKeyException.class,
                 () -> MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone()));
  }

  private Fixture installFixture(boolean restricted) throws Exception {
    return installFixtureForAlias(newAlias(), restricted);
  }

  private Fixture installFixtureForAlias(String alias, boolean restricted) throws Exception {
    aliases.add(alias);
    SecretKey hmacKey = KeyStoreHelper.createKeyStoreEntryHmac(alias, false, restricted);
    byte[] salt = "migration-salt-01".getBytes(StandardCharsets.US_ASCII);
    PassphraseBasedKdf kdf = new PassphraseBasedKdf();
    kdf.setParameters(new PassphraseBasedKdf.Params(2, 65536, 1).serialize());
    kdf.setHmacKey(hmacKey);
    SecureSecretKeySpec wrappingKey = kdf.deriveKey(PASSPHRASE, salt);
    byte[] iv = Util.getSecretBytes(12);
    byte[] combined = Util.combine(ENCRYPTION_SECRET, MAC_SECRET);
    byte[] ciphertext;
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, wrappingKey, new GCMParameterSpec(128, iv));
      ciphertext = cipher.doFinal(combined);
    } finally {
      wrappingKey.destroy();
      Arrays.fill(combined, (byte) 0);
    }

    preferences.edit()
        .putString("passphrase_salt", Base64.encodeWithPadding(salt))
        .putString("kdf_parameters", kdf.getParameters())
        .putLong("kdf_elapsed", 1)
        .putString("encryption_iv", Base64.encodeWithPadding(iv))
        .putString("master_secret", Base64.encodeWithPadding(ciphertext))
        .putBoolean("passphrase_initialized", true)
        .putBoolean("keystore_initialized", true)
        .putString("keystore_alias", alias)
        .putBoolean(UNLOCKED_REQUIRED, restricted)
        .commit();

    return new Fixture(alias);
  }

  private Fixture installNoHmacFixture() throws Exception {
    byte[] salt = "legacy-no-hmac-01".getBytes(StandardCharsets.US_ASCII);
    PassphraseBasedKdf kdf = new PassphraseBasedKdf();
    kdf.setParameters(new PassphraseBasedKdf.Params(2, 65536, 1).serialize());
    SecureSecretKeySpec wrappingKey = kdf.deriveKey(PASSPHRASE, salt);
    byte[] iv = Util.getSecretBytes(12);
    byte[] combined = Util.combine(ENCRYPTION_SECRET, MAC_SECRET);
    byte[] ciphertext;
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, wrappingKey, new GCMParameterSpec(128, iv));
      ciphertext = cipher.doFinal(combined);
    } finally {
      wrappingKey.destroy();
      Arrays.fill(combined, (byte) 0);
    }

    preferences.edit()
        .putString("passphrase_salt", Base64.encodeWithPadding(salt))
        .putString("kdf_parameters", kdf.getParameters())
        .putLong("kdf_elapsed", 1)
        .putString("encryption_iv", Base64.encodeWithPadding(iv))
        .putString("master_secret", Base64.encodeWithPadding(ciphertext))
        .putBoolean("passphrase_initialized", true)
        .putBoolean("keystore_initialized", false)
        .remove("keystore_alias")
        .putBoolean(UNLOCKED_REQUIRED, false)
        .commit();

    return new Fixture(null);
  }

  private String newAlias() {
    return "passphrase-migration-test-" + UUID.randomUUID();
  }

  private Context contextWithPreferences(SharedPreferences replacement) {
    return new ContextWrapper(context) {
      @Override
      public SharedPreferences getSharedPreferences(String name, int mode) {
        return PREFERENCES.equals(name) ? replacement : super.getSharedPreferences(name, mode);
      }
    };
  }

  private static SharedPreferences interceptCommits(SharedPreferences delegate,
                                                    Set<Integer> returnFalseAfterWrite,
                                                    Set<Integer> returnFalseBeforeWrite,
                                                    AtomicInteger commitCount)
  {
    return interceptCommits(delegate, returnFalseAfterWrite, returnFalseBeforeWrite, commitCount, null);
  }

  private static SharedPreferences interceptCommits(SharedPreferences delegate,
                                                    Set<Integer> returnFalseAfterWrite,
                                                    Set<Integer> returnFalseBeforeWrite,
                                                    AtomicInteger commitCount,
                                                    CommitHook commitHook)
  {
    return (SharedPreferences) Proxy.newProxyInstance(
        SharedPreferences.class.getClassLoader(),
        new Class<?>[] {SharedPreferences.class},
        (proxy, method, args) -> {
          if ("edit".equals(method.getName())) {
            SharedPreferences.Editor editor = delegate.edit();
            SharedPreferences.Editor[] wrappedEditor = new SharedPreferences.Editor[1];
            wrappedEditor[0] = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[] {SharedPreferences.Editor.class},
                (editorProxy, editorMethod, editorArgs) -> {
                  if ("commit".equals(editorMethod.getName())) {
                    int ordinal = commitCount.incrementAndGet();
                    if (returnFalseBeforeWrite.contains(ordinal)) {
                      return false;
                    }
                    Object result = invoke(editorMethod, editor, editorArgs);
                    if (commitHook != null) {
                      try {
                        commitHook.afterCommit(ordinal);
                      } catch (Exception e) {
                        throw new AssertionError("Could not apply the test commit hook", e);
                      }
                    }
                    return returnFalseAfterWrite.contains(ordinal) ? false : result;
                  }
                  Object result = invoke(editorMethod, editor, editorArgs);
                  return result == editor ? wrappedEditor[0] : result;
                });
            return wrappedEditor[0];
          }
          return invoke(method, delegate, args);
        });
  }

  private interface CommitHook {
    void afterCommit(int ordinal) throws Exception;
  }

  private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  private static Set<Integer> setOf(int... values) {
    Set<Integer> result = new HashSet<>();
    for (int value : values) {
      result.add(value);
    }
    return result;
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("Timed out waiting for the attempt race");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  private String readPersistedPreferenceString(String key) throws Exception {
    try (InputStream input = new FileInputStream(persistedPreferencesFile())) {
      XmlPullParser parser = Xml.newPullParser();
      parser.setInput(input, "utf-8");
      for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
        if (event == XmlPullParser.START_TAG && "string".equals(parser.getName()) &&
            key.equals(parser.getAttributeValue(null, "name"))) {
          return parser.nextText();
        }
      }
      return null;
    }
  }

  private Set<String> readPersistedPreferenceStringSet(String key) throws Exception {
    try (InputStream input = new FileInputStream(persistedPreferencesFile())) {
      XmlPullParser parser = Xml.newPullParser();
      parser.setInput(input, "utf-8");
      for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
        if (event == XmlPullParser.START_TAG && "set".equals(parser.getName()) &&
            key.equals(parser.getAttributeValue(null, "name"))) {
          int setDepth = parser.getDepth();
          Set<String> values = new HashSet<>();
          while (true) {
            event = parser.next();
            if (event == XmlPullParser.END_TAG && parser.getDepth() == setDepth) {
              return values;
            }
            if (event == XmlPullParser.START_TAG && "string".equals(parser.getName())) {
              values.add(parser.nextText());
            }
          }
        }
      }
      return new HashSet<>();
    }
  }

  private File persistedPreferencesFile() {
    return persistedPreferencesFile(preferenceName);
  }

  private File persistedPreferencesFile(String name) {
    return new File(appContext.getApplicationInfo().dataDir, "shared_prefs/" + name + ".xml");
  }

  private byte[] readPersistedPreferences() throws IOException {
    try (InputStream input = new FileInputStream(persistedPreferencesFile());
         ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096];
      int count;
      while ((count = input.read(buffer)) != -1) {
        output.write(buffer, 0, count);
      }
      return output.toByteArray();
    }
  }

  private void writePersistedPreferences(byte[] contents) throws IOException {
    File file = persistedPreferencesFile();
    try (FileOutputStream output = new FileOutputStream(file)) {
      output.write(contents);
      output.flush();
      output.getFD().sync();
    }
  }

  private SharedPreferences restartPreferencesFromXml(byte[] contents) throws IOException {
    String name = preferenceName + "-restart-" + UUID.randomUUID();
    extraPreferenceNames.add(name);
    File file = persistedPreferencesFile(name);
    try (FileOutputStream output = new FileOutputStream(file)) {
      output.write(contents);
      output.flush();
      output.getFD().sync();
    }
    return appContext.getSharedPreferences(name, Context.MODE_PRIVATE);
  }

  private static boolean keyExists(String alias) throws Exception {
    KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
    keyStore.load(null);
    return keyStore.containsAlias(alias);
  }

  private static final class Fixture {
    private final String alias;

    private Fixture(String alias) {
      this.alias = alias;
    }
  }
}
