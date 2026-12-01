package org.thoughtcrime.securesms.audio;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRouting;
import android.os.Build;

import androidx.annotation.Nullable;

import org.signal.core.util.logging.Log;

/** Selects an already-connected Bluetooth microphone for one voice-note recorder only. */
final class VoiceNoteAudioInput implements AutoCloseable {

  private static final String TAG = Log.tag(VoiceNoteAudioInput.class);

  private final AudioRouting routing;
  private final AudioManager audioManager;
  private final AudioDeviceInfo preferredDevice;
  private final AudioRouting.OnRoutingChangedListener routingChangedListener;

  private boolean closed;

  private VoiceNoteAudioInput(AudioRouting routing, AudioManager audioManager, AudioDeviceInfo preferredDevice) {
    this.routing       = routing;
    this.audioManager  = audioManager;
    this.preferredDevice = preferredDevice;
    this.routingChangedListener = this::onRoutingChanged;
  }

  @Nullable
  static VoiceNoteAudioInput preferBluetoothInput(AudioRouting routing, AudioManager audioManager) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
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
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        routing.addOnRoutingChangedListener(input.routingChangedListener, null);
      }
      return input;
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not select Bluetooth input; using the phone default.", e);
      clearPreferredDevice(routing);
      return null;
    }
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
    clearPreferredDevice(routing);
    return true;
  }

  private void onRoutingChanged(AudioRouting ignored) {
    synchronized (this) {
      if (closed) {
        return;
      }
    }

    try {
      if (clearPreferredDeviceIfDisconnected(routing, preferredDevice, audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS))) {
        Log.i(TAG, "Bluetooth microphone disconnected; returning voice-note recording to the phone default.");
      }
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not recheck Bluetooth input; leaving recorder routing unchanged.", e);
    }
  }

  private void clearPreferredDevice() {
    clearPreferredDevice(routing);
  }

  private static void clearPreferredDevice(AudioRouting routing) {
    try {
      routing.setPreferredDevice(null);
    } catch (RuntimeException e) {
      Log.w(TAG, "Could not clear the recorder's preferred audio input.", e);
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

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      try {
        routing.removeOnRoutingChangedListener(routingChangedListener);
      } catch (RuntimeException e) {
        Log.w(TAG, "Could not remove recorder routing listener.", e);
      }
    }
    clearPreferredDevice();
  }
}
