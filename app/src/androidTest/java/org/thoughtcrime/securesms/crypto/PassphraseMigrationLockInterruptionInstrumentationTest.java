package org.thoughtcrime.securesms.crypto;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.signal.core.util.Base64;
import org.signal.core.util.Util;
import org.signal.core.util.crypto.KeyStoreHelper;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Requires an operator to lock and unlock the allocated API 35 emulator at logged phase barriers. */
@RunWith(AndroidJUnit4.class)
public final class PassphraseMigrationLockInterruptionInstrumentationTest {

  private static final String TAG = "PassphraseMigrationLockTest";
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
  private android.content.SharedPreferences preferences;
  private String preferenceName;
  private String oldAlias;

  @Before
  public void setUp() throws Exception {
    Assume.assumeTrue("This interruption test requires API 35+", Build.VERSION.SDK_INT >= 35);
    KeyguardManager keyguard = InstrumentationRegistry.getInstrumentation()
        .getTargetContext().getSystemService(KeyguardManager.class);
    Assume.assumeNotNull(keyguard);
    Assume.assumeTrue("Configure a secure lock screen", keyguard.isKeyguardSecure());
    Assume.assumeTrue("The device must start unlocked", !keyguard.isDeviceLocked());

    preferenceName = "MasterKeys-passphrase-lock-interruption-" + UUID.randomUUID();
    Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    context = new ContextWrapper(appContext) {
      @Override
      public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
        return super.getSharedPreferences(PREFERENCES.equals(name) ? preferenceName : name, mode);
      }
    };
    preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    preferences.edit().clear().commit();
    installLegacyWrapper();
  }

  @After
  public void tearDown() {
    if (preferences == null) {
      return;
    }
    Set<String> pending = preferences.getStringSet(RETIRE_ALIASES, null);
    String activeAlias = preferences.getString("keystore_alias", null);
    preferences.edit().clear().commit();
    if (pending != null) {
      for (String alias : pending) {
        KeyStoreHelper.deleteKeyStoreEntry(alias);
      }
    }
    if (activeAlias != null) {
      KeyStoreHelper.deleteKeyStoreEntry(activeAlias);
    }
    if (oldAlias != null) {
      KeyStoreHelper.deleteKeyStoreEntry(oldAlias);
    }
  }

  @Test
  public void lockAtDurableSwitchGateRetainsLegacyWrapperAndRetryMigratesAfterUnlock() throws Exception {
    KeyguardManager keyguard = InstrumentationRegistry.getInstrumentation()
        .getTargetContext().getSystemService(KeyguardManager.class);
    String originalWrapper = preferences.getString("master_secret", null);
    PassphraseAttempt attempt = new PassphraseAttempt(() -> {
      Log.i(TAG, "WAITING_FOR_DEVICE_LOCK_BEFORE_MIGRATION_SWITCH");
      waitForLockState(keyguard, true);
      Log.i(TAG, "DEVICE_LOCKED_AT_MIGRATION_SWITCH_GATE");
    }, null);

    assertThrows(DeviceLockedException.class,
                 () -> MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone(), attempt));

    assertEquals(oldAlias, preferences.getString("keystore_alias", null));
    assertEquals(originalWrapper, preferences.getString("master_secret", null));
    assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
    assertTrue(keyExists(oldAlias));
    Log.i(TAG, "PRECOMMIT_LOCK_DENIAL_CONFIRMED");
    Log.i(TAG, "WAITING_FOR_DEVICE_UNLOCK_AFTER_MIGRATION_DENIAL");
    waitForLockState(keyguard, false);

    MasterSecret recovered = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
    try {
      assertArrayEquals(ENCRYPTION_SECRET, recovered.getEncryptionKey().getEncoded());
      assertArrayEquals(MAC_SECRET, recovered.getMacKey().getEncoded());
      assertTrue(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertFalse(preferences.contains(RETIRE_ALIASES));
      assertFalse(keyExists(oldAlias));
    } finally {
      recovered.destroy();
    }
    Log.i(TAG, "POST_UNLOCK_MIGRATION_CONFIRMED");
  }

  private void installLegacyWrapper() throws Exception {
    oldAlias = "passphrase-lock-migration-test-" + UUID.randomUUID();
    SecretKey hmacKey = KeyStoreHelper.createKeyStoreEntryHmac(oldAlias, false, false);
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
        .putString("keystore_alias", oldAlias)
        .putBoolean(UNLOCKED_REQUIRED, false)
        .commit();
  }

  private static void waitForLockState(KeyguardManager keyguard, boolean locked) {
    long deadline = System.currentTimeMillis() + 180_000;
    while (keyguard.isDeviceLocked() != locked && System.currentTimeMillis() < deadline) {
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while waiting for device lock state", e);
      }
    }
    assertEquals("Device lock state did not become " + locked, locked, keyguard.isDeviceLocked());
  }

  private static boolean keyExists(String alias) throws Exception {
    java.security.KeyStore keyStore = java.security.KeyStore.getInstance("AndroidKeyStore");
    keyStore.load(null);
    return keyStore.containsAlias(alias);
  }
}
