package org.thoughtcrime.securesms.audio;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRouting;

import androidx.annotation.Nullable;

import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.flags.CollieFlags;
import org.thoughtcrime.securesms.keyvalue.SignalStore;

/** Selects an already-connected Bluetooth microphone for one voice-note recorder only. */
final class VoiceNoteAudioInput implements AutoCloseable {

  private static final String TAG = Log.tag(VoiceNoteAudioInput.class);

  private final AudioRouting routing;
  private final AudioManager audioManager;
  private final AudioDeviceInfo preferredDevice;
  private final AudioRouting.OnRoutingChangedListener routingChangedListener;

  private boolean closed;
  private boolean preferredCleared;

  private VoiceNoteAudioInput(AudioRouting routing, AudioManager audioManager, AudioDeviceInfo preferredDevice) {
    this.routing       = routing;
    this.audioManager  = audioManager;
    this.preferredDevice = preferredDevice;
    this.routingChangedListener = this::onRoutingChanged;
  }

  @Nullable
  static VoiceNoteAudioInput preferBluetoothInput(AudioRouting routing, @Nullable AudioManager audioManager) {
    if (!CollieFlags.INSTANCE.getBluetoothVoiceNoteInput()) {
      return null;
    }
    boolean optedIn = shouldPreferBluetoothInput(true, SignalStore.labs().getBluetoothVoiceNoteInput());
    return preferBluetoothInput(routing, audioManager, optedIn);
  }

  @Nullable
  static VoiceNoteAudioInput preferBluetoothInput(AudioRouting routing, @Nullable AudioManager audioManager, boolean enabled) {
    if (!enabled) {
      return null;
    }

    if (audioManager == null) {
      return null;
    }

    AudioDeviceInfo bluetoothInput;
    try {
      bluetoothInput = findBluetoothInput(audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS));
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not inspect connected audio inputs; using the phone default.", e);
      return null;
    }

    if (bluetoothInput == null) {
      return null;
    }

    VoiceNoteAudioInput input = new VoiceNoteAudioInput(routing, audioManager, bluetoothInput);
    if (!applyPreferredDevice(routing, bluetoothInput)) {
      return null;
    }

    try {
      routing.addOnRoutingChangedListener(input.routingChangedListener, null);
      return input;
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not select Bluetooth input; using the phone default.", e);
      clearPreferredDevice(routing);
      return null;
    }
  }

  static boolean shouldPreferBluetoothInput(boolean isTrailBlazer, boolean isOptedIn) {
    return isTrailBlazer && isOptedIn;
  }

  static boolean applyPreferredDevice(AudioRouting routing, AudioDeviceInfo device) {
    try {
      if (routing.setPreferredDevice(device)) {
        return true;
      }
      Log.i(TAG, "Recorder rejected Bluetooth input; using the phone default.");
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not select Bluetooth input; using the phone default.", e);
    }
    clearPreferredDevice(routing);
    return false;
  }

  @Nullable
  static AudioDeviceInfo findBluetoothInput(AudioDeviceInfo[] inputs) {
    for (AudioDeviceInfo input : inputs) {
      if (input.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
          input.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) {
        return input;
      }
    }
    return null;
  }

  static boolean isConnected(AudioDeviceInfo device, AudioDeviceInfo[] inputs) {
    for (AudioDeviceInfo input : inputs) {
      if (input.getId() == device.getId()) {
        return true;
      }
    }
    return false;
  }

  static boolean clearPreferredDeviceIfDisconnected(AudioRouting routing, AudioDeviceInfo preferredDevice, AudioDeviceInfo[] inputs) {
    if (isConnected(preferredDevice, inputs)) {
      return false;
    }
    return clearPreferredDevice(routing);
  }

  private void onRoutingChanged(AudioRouting ignored) {
    refreshPreferredInput();
  }

  synchronized void refreshPreferredInput() {
    if (closed || preferredCleared) {
      return;
    }

    try {
      if (clearPreferredDeviceIfDisconnected(routing, preferredDevice, audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS))) {
        preferredCleared = true;
        Log.i(TAG, "Bluetooth microphone disconnected; returning voice-note recording to the phone default.");
      }
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not recheck Bluetooth input; leaving recorder routing unchanged.", e);
    }
  }

  private void clearPreferredDevice() {
    clearPreferredDevice(routing);
  }

  private static boolean clearPreferredDevice(AudioRouting routing) {
    try {
      return routing.setPreferredDevice(null);
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not clear the recorder's preferred audio input.", e);
      return false;
    }
  }

  @Override
  public void close() {
    synchronized (this) {
      if (closed) {
        return;
      }
      closed = true;
    }

    try {
      routing.removeOnRoutingChangedListener(routingChangedListener);
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not remove recorder routing listener.", e);
    }
    clearPreferredDevice();
  }
}
