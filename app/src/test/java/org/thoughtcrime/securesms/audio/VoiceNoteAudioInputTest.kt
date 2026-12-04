package org.thoughtcrime.securesms.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceNoteAudioInputTest {

  @Test
  fun `Bluetooth input requires TrailBlazer and explicit opt in`() {
    assertFalse(VoiceNoteAudioInput.shouldPreferBluetoothInput(true, false))
    assertFalse(VoiceNoteAudioInput.shouldPreferBluetoothInput(false, true))
    assertTrue(VoiceNoteAudioInput.shouldPreferBluetoothInput(true, true))
  }

  @Test
  fun `default off bypasses Bluetooth device inspection`() {
    val routing = mockk<AudioRouting>(relaxed = true)
    val audioManager = mockk<AudioManager>()

    assertTrue(VoiceNoteAudioInput.preferBluetoothInput(routing, audioManager, false) == null)

    verify(exactly = 0) { audioManager.getDevices(any()) }
    verify(exactly = 0) { routing.setPreferredDevice(any()) }
  }

  @Test
  fun `opt in with no headset input leaves phone routing unchanged`() {
    val routing = mockk<AudioRouting>(relaxed = true)
    val audioManager = mockk<AudioManager>()
    val phoneInput = audioDevice(type = AudioDeviceInfo.TYPE_BUILTIN_MIC, id = 1)
    val bluetoothOutput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, id = 2)
    every { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) } returns arrayOf(phoneInput, bluetoothOutput)

    assertTrue(VoiceNoteAudioInput.preferBluetoothInput(routing, audioManager, true) == null)

    verify(exactly = 1) { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) }
    verify(exactly = 0) { routing.setPreferredDevice(any()) }
  }

  @Test
  fun `selects the first connected bluetooth input and ignores output-only bluetooth`() {
    val wiredInput = audioDevice(type = AudioDeviceInfo.TYPE_WIRED_HEADSET, id = 1)
    val bluetoothOutput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, id = 2)
    val bluetoothInput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 3)
    val bleInput = audioDevice(type = AudioDeviceInfo.TYPE_BLE_HEADSET, id = 4)

    assertSame(bluetoothInput, VoiceNoteAudioInput.findBluetoothInput(arrayOf(wiredInput, bluetoothOutput, bluetoothInput, bleInput)))
  }

  @Test
  fun `returns no preferred input when only phone or output devices are connected`() {
    val phoneInput = audioDevice(type = AudioDeviceInfo.TYPE_BUILTIN_MIC, id = 1)
    val bluetoothOutput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, id = 2)

    assertTrue(VoiceNoteAudioInput.findBluetoothInput(arrayOf(phoneInput, bluetoothOutput)) == null)
  }

  @Test
  fun `recognizes a disconnected preferred input`() {
    val preferred = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 8)
    val anotherInput = audioDevice(type = AudioDeviceInfo.TYPE_BLE_HEADSET, id = 9)

    assertTrue(VoiceNoteAudioInput.isConnected(preferred, arrayOf(preferred, anotherInput)))
    assertFalse(VoiceNoteAudioInput.isConnected(preferred, arrayOf(anotherInput)))
  }

  @Test
  fun `clears the recorder preference when the preferred bluetooth input disconnects`() {
    val routing = mockk<AudioRouting>()
    val preferred = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 8)
    val remainingInput = audioDevice(type = AudioDeviceInfo.TYPE_BUILTIN_MIC, id = 9)
    every { routing.setPreferredDevice(null) } returns true

    assertTrue(VoiceNoteAudioInput.clearPreferredDeviceIfDisconnected(routing, preferred, arrayOf(remainingInput)))

    verify(exactly = 1) { routing.setPreferredDevice(null) }
  }

  @Test
  fun `keeps the recorder preference while bluetooth input remains connected`() {
    val routing = mockk<AudioRouting>(relaxed = true)
    val preferred = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 8)

    assertFalse(VoiceNoteAudioInput.clearPreferredDeviceIfDisconnected(routing, preferred, arrayOf(preferred)))

    verify(exactly = 0) { routing.setPreferredDevice(null) }
  }

  @Test
  fun `clears the recorder preference when bluetooth selection is rejected`() {
    val routing = mockk<AudioRouting>()
    val bluetoothInput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 2)
    every { routing.setPreferredDevice(bluetoothInput) } returns false
    every { routing.setPreferredDevice(null) } returns true

    assertFalse(VoiceNoteAudioInput.applyPreferredDevice(routing, bluetoothInput))

    verify(exactly = 1) { routing.setPreferredDevice(null) }
  }

  @Test
  fun `clears the recorder preference when bluetooth selection throws`() {
    val routing = mockk<AudioRouting>()
    val bluetoothInput = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 2)
    every { routing.setPreferredDevice(bluetoothInput) } throws IllegalArgumentException("unavailable")
    every { routing.setPreferredDevice(null) } returns true

    assertFalse(VoiceNoteAudioInput.applyPreferredDevice(routing, bluetoothInput))

    verify(exactly = 1) { routing.setPreferredDevice(null) }
  }

  @Test
  fun `resume rechecks a disconnected preference when the first clear is rejected`() {
    val routing = mockk<AudioRouting>(relaxed = true)
    val audioManager = mockk<AudioManager>()
    val headset = audioDevice(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, id = 8)
    val phone = audioDevice(type = AudioDeviceInfo.TYPE_BUILTIN_MIC, id = 9)
    var inputs = arrayOf(headset, phone)
    every { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) } answers { inputs }
    every { routing.setPreferredDevice(headset) } returns true
    every { routing.setPreferredDevice(null) } returnsMany listOf(false, true, true)

    requireNotNull(VoiceNoteAudioInput.preferBluetoothInput(routing, audioManager, true)).use { input ->
      inputs = arrayOf(phone)
      input.refreshPreferredInput()
      input.refreshPreferredInput()
      input.refreshPreferredInput()
      verify(exactly = 2) { routing.setPreferredDevice(null) }
    }
  }

  private fun audioDevice(type: Int, id: Int): AudioDeviceInfo {
    return mockk<AudioDeviceInfo>().also { device ->
      every { device.type } returns type
      every { device.id } returns id
    }
  }
}
