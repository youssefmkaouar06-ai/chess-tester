package com.chesstester.glasses

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

/**
 * Speaks through the phone's own speaker only. Moves are meant to be heard by everyone at the board,
 * so if Android sends the sound to the glasses or to headphones, it is stopped.
 */
class PhoneVoice(private val context: Context, private val onNoSpeaker: () -> Unit) {
  private val main = Handler(Looper.getMainLooper())
  private val audio = context.getSystemService(AudioManager::class.java)
  private val waiting = ArrayDeque<File>()
  private var player: MediaPlayer? = null
  private var ready = false
  private var round = 0
  private var count = 0

  private val tts: TextToSpeech = TextToSpeech(context) { status -> main.post { setUp(status) } }

  private fun setUp(status: Int) {
    if (status != TextToSpeech.SUCCESS) return
    tts.setLanguage(Locale.US)
    tts.setOnUtteranceProgressListener(
        object : UtteranceProgressListener() {
          override fun onStart(id: String?) = Unit

          @Deprecated("Deprecated in Java") override fun onError(id: String?) = Unit

          override fun onDone(id: String?) {
            main.post {
              val file = fileFor(id ?: return@post)
              if (id.startsWith("$round-")) waiting.addLast(file) else file.delete()
              playNext()
            }
          }
        }
    )
    ready = true
  }

  private fun fileFor(id: String) = File(context.cacheDir, "say-$id.wav")

  fun say(text: String, interrupt: Boolean) {
    if (!ready || text.isBlank()) return
    if (interrupt) stop()
    val id = "$round-${count++}"
    tts.synthesizeToFile(text, Bundle(), fileFor(id), id)
  }

  fun stop() {
    round++
    tts.stop()
    waiting.forEach { it.delete() }
    waiting.clear()
    finish()
  }

  fun close() {
    stop()
    tts.shutdown()
  }

  private fun finish() {
    player?.release()
    player = null
  }

  private fun playNext() {
    if (player != null) return
    val file = waiting.removeFirstOrNull() ?: return
    val speaker =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
          it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
    val next = MediaPlayer()
    player = next
    try {
      next.setAudioAttributes(
          AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_MEDIA)
              .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
              .build()
      )
      next.setDataSource(file.path)
      next.prepare()
      if (speaker == null || !next.setPreferredDevice(speaker)) return silent(next, file)
      next.setOnCompletionListener { done(it, file) }
      // Start muted, and turn the sound up only once it is really coming out of the phone.
      next.setVolume(0f, 0f)
      next.start()
      main.postDelayed({ checkSpeaker(next, file, 5) }, 80)
    } catch (e: Exception) {
      done(next, file)
    }
  }

  private fun checkSpeaker(next: MediaPlayer, file: File, tries: Int) {
    if (player !== next) return
    val type = next.routedDevice?.type
    when {
      type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> {
        next.addOnRoutingChangedListener(
            { if (player === next && next.routedDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) silent(next, file) },
            main,
        )
        next.seekTo(0)
        next.setVolume(1f, 1f)
      }
      tries > 0 -> main.postDelayed({ checkSpeaker(next, file, tries - 1) }, 80)
      else -> silent(next, file)
    }
  }

  private fun silent(which: MediaPlayer, file: File) {
    onNoSpeaker()
    done(which, file)
  }

  private fun done(which: MediaPlayer, file: File) {
    file.delete()
    if (player === which) {
      finish()
      playNext()
    }
  }
}
