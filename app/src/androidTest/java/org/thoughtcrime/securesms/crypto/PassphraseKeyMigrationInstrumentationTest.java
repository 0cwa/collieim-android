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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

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
  private SharedPreferences preferences;
  private String preferenceName;
  private final Set<String> aliases = new HashSet<>();

  @Before
  public void setUp() {
    Assume.assumeTrue("The migration contract is API 35+", Build.VERSION.SDK_INT >= 35);
    preferenceName = "MasterKeys-passphrase-migration-test-" + UUID.randomUUID();
    Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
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
    preferences.edit().clear().commit();
    for (String alias : aliases) {
      KeyStoreHelper.deleteKeyStoreEntry(alias);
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
    AtomicInteger checks = new AtomicInteger();

    assertThrows(CancellationException.class,
                 () -> MasterSecretUtil.getMasterSecret(context,
                                                       PASSPHRASE.clone(),
                                                       () -> checks.incrementAndGet() >= 3));

    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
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

  @Test
  public void failedCommitRestoresOldWrapperInSharedPreferencesMemory() throws Exception {
    Fixture fixture = installFixture(false);
    String originalWrapper = preferences.getString("master_secret", null);
    Context failedCommitContext = new ContextWrapper(context) {
      @Override
      public SharedPreferences getSharedPreferences(String name, int mode) {
        return failNextCommit(super.getSharedPreferences(name, mode));
      }
    };

    assertThrows(AssertionError.class,
                 () -> MasterSecretUtil.getMasterSecret(failedCommitContext, PASSPHRASE.clone()));

    assertEquals(fixture.alias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(fixture.alias));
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

  private String newAlias() {
    return "passphrase-migration-test-" + UUID.randomUUID();
  }

  private static boolean keyExists(String alias) throws Exception {
    KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
    keyStore.load(null);
    return keyStore.containsAlias(alias);
  }

  private static SharedPreferences failNextCommit(SharedPreferences delegate) {
    return (SharedPreferences) Proxy.newProxyInstance(
        SharedPreferences.class.getClassLoader(),
        new Class<?>[] {SharedPreferences.class},
        (proxy, method, args) -> {
          if ("edit".equals(method.getName())) {
            SharedPreferences.Editor editor = delegate.edit();
            return Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[] {SharedPreferences.Editor.class},
                (editorProxy, editorMethod, editorArgs) -> {
                  try {
                    Object result = editorMethod.invoke(editor, editorArgs);
                    return "commit".equals(editorMethod.getName()) ? false : result;
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });
          }
          try {
            return method.invoke(delegate, args);
          } catch (InvocationTargetException e) {
            throw e.getCause();
          }
        });
  }

  private static final class Fixture {
    private final String alias;

    private Fixture(String alias) {
      this.alias = alias;
    }
  }
}
