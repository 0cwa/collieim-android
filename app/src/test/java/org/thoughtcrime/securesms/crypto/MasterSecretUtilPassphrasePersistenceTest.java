package org.thoughtcrime.securesms.crypto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;
import java.util.UUID;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = Application.class, sdk = 35)
public final class MasterSecretUtilPassphrasePersistenceTest {

  @Test
  public void uncertainPreferencesRejectUnlockAndChangeBeforeMutating() throws Exception {
    Context appContext = ApplicationProvider.getApplicationContext();
    String preferenceName = "MasterKeys-passphrase-uncertain-" + UUID.randomUUID();
    SharedPreferences preferences = appContext.getSharedPreferences(preferenceName, Context.MODE_PRIVATE);
    preferences.edit().putString("marker", "unchanged").commit();

    Context context = new ContextWrapper(appContext) {
      @Override
      public SharedPreferences getSharedPreferences(String name, int mode) {
        return "MasterKeys".equals(name) ? preferences : super.getSharedPreferences(name, mode);
      }
    };

    markPersistenceUncertain(preferences);
    MasterSecret masterSecret = new MasterSecret(new byte[32], new byte[32]);
    try {
      assertThrows(PassphrasePersistenceUncertainException.class,
                   () -> MasterSecretUtil.getMasterSecret(context, "unused passphrase".toCharArray()));
      assertThrows(PassphrasePersistenceUncertainException.class,
                   () -> MasterSecretUtil.changeMasterSecretPassphrase(context,
                                                                       masterSecret,
                                                                       "unused replacement".toCharArray()));

      assertEquals("unchanged", preferences.getString("marker", null));
    } finally {
      masterSecret.destroy();
      preferences.edit().clear().commit();
    }
  }

  private static void markPersistenceUncertain(SharedPreferences preferences) throws Exception {
    Method marker = MasterSecretUtil.class.getDeclaredMethod("markPassphrasePersistenceUncertain",
                                                            SharedPreferences.class);
    marker.setAccessible(true);
    marker.invoke(null, preferences);
  }
}
