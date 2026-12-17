package org.thoughtcrime.securesms.crypto;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.signal.core.util.crypto.KeyStoreHelper;

import java.util.Arrays;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public final class PassphraseLegacyApiCompatibilityInstrumentationTest {

  private static final String PREFERENCES = "MasterKeys";
  private static final String UNLOCKED_REQUIRED = "keystore_unlocked_device_required";
  private static final char[] PASSPHRASE = "legacy API compatibility passphrase".toCharArray();

  private Context context;
  private android.content.SharedPreferences preferences;
  private String preferenceName;
  private String alias;

  @Before
  public void setUp() {
    Assume.assumeTrue("This test verifies the pre-API-35 behavior", Build.VERSION.SDK_INT < 35);
    preferenceName = "MasterKeys-passphrase-legacy-api-test-" + UUID.randomUUID();
    Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    context = new ContextWrapper(appContext) {
      @Override
      public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
        return super.getSharedPreferences(PREFERENCES.equals(name) ? preferenceName : name, mode);
      }
    };
    preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    preferences.edit().clear().commit();
  }

  @After
  public void tearDown() {
    if (preferences != null) {
      if (alias == null) {
        alias = preferences.getString("keystore_alias", null);
      }
      preferences.edit().clear().commit();
    }
    if (alias != null) {
      KeyStoreHelper.deleteKeyStoreEntry(alias);
    }
  }

  @Test
  public void freshPassphraseSetupKeepsLegacyKeyBehavior() throws Exception {
    char[] passphrase = PASSPHRASE.clone();
    MasterSecret created = null;
    byte[] encryption = null;
    byte[] mac = null;
    try {
      created = MasterSecretUtil.generateMasterSecret(context, passphrase);
      encryption = created.getEncryptionKey().getEncoded().clone();
      mac = created.getMacKey().getEncoded().clone();
      alias = preferences.getString("keystore_alias", null);

      assertTrue(preferences.getBoolean("keystore_initialized", false));
      assertFalse(preferences.getBoolean(UNLOCKED_REQUIRED, false));
      assertTrue(alias != null && !alias.isEmpty());

      MasterSecret recovered = MasterSecretUtil.getMasterSecret(context, PASSPHRASE.clone());
      try {
        assertArrayEquals(encryption, recovered.getEncryptionKey().getEncoded());
        assertArrayEquals(mac, recovered.getMacKey().getEncoded());
      } finally {
        recovered.destroy();
      }
    } finally {
      if (encryption != null) {
        Arrays.fill(encryption, (byte) 0);
      }
      if (mac != null) {
        Arrays.fill(mac, (byte) 0);
      }
      Arrays.fill(passphrase, (char) 0);
      if (created != null) {
        created.destroy();
      }
    }
  }
}
