package org.thoughtcrime.securesms.preferences.widgets;

import androidx.annotation.NonNull;

import org.signal.core.util.Util;

import java.util.HashSet;
import java.util.Set;

public class PassphraseLockTriggerPreference {

  private static final String SCREEN_OFF_TIMEOUT = "timeout";

  private final Set<String> triggers;

  public PassphraseLockTriggerPreference(Set<String> triggers) {
    this.triggers = triggers;
  }

  public boolean isTimeoutEnabled() {
    return triggers.contains(SCREEN_OFF_TIMEOUT);
  }

  public PassphraseLockTriggerPreference withScreenOffTimeoutEnabled(boolean enabled) {
    Set<String> updated = new HashSet<>(triggers);
    if (enabled) {
      updated.add(SCREEN_OFF_TIMEOUT);
    } else {
      updated.remove(SCREEN_OFF_TIMEOUT);
    }
    return new PassphraseLockTriggerPreference(updated);
  }

  public Set<String> getTriggers() {
    return triggers;
  }

  @NonNull
  @Override
  public String toString() {
    return triggers.isEmpty() ? "none" : Util.join(triggers, " ");
  }
}
