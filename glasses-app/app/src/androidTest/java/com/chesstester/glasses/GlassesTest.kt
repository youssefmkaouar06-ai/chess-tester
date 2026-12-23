package com.chesstester.glasses

import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.GlassesModel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the whole app with Meta's simulated glasses looking at a drawn chessboard. */
@RunWith(AndroidJUnit4::class)
class GlassesTest {
  private lateinit var app: ActivityScenario<MainActivity>

  private fun js(code: String): String {
    var answer = ""
    val wait = CountDownLatch(1)
    app.onActivity {
      val web = it.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as WebView
      web.evaluateJavascript(code) { text ->
        answer = text
        wait.countDown()
      }
    }
    wait.await(20, TimeUnit.SECONDS)
    return answer
  }

  private fun waitFor(what: String, code: String) {
    repeat(90) {
      if (js(code) == "true") {
        println("OK: $what")
        return
      }
      Thread.sleep(1000)
    }
    fail("$what. The page says: " + js("document.getElementById('say').innerText"))
  }

  @Test
  fun readsTheBoardThroughTheGlasses() {
    val test = InstrumentationRegistry.getInstrumentation()
    val phone = test.targetContext
    for (name in listOf("BLUETOOTH_CONNECT", "CAMERA")) {
      test.uiAutomation.executeShellCommand("pm grant ${phone.packageName} android.permission.$name").close()
    }
    val video = File(phone.cacheDir, "board.mp4")
    test.context.assets.open("board.mp4").use { from -> video.outputStream().use { from.copyTo(it) } }

    val kit = MockDeviceKit.getInstance(phone)
    kit.enable()
    val glasses = kit.pairGlasses(GlassesModel.RAYBAN_META).getOrThrow()
    glasses.powerOn()
    glasses.unfold()
    glasses.don()
    glasses.services.camera.setCameraFeed(Uri.fromFile(video))
    kit.permissions.set(Permission.CAMERA, PermissionStatus.Granted)

    app = ActivityScenario.launch(MainActivity::class.java)
    waitFor("Stockfish is ready", "typeof ready !== 'undefined' && ready")
    js("document.getElementById('camera').click()")
    waitFor("Pictures arrive from the glasses", "!!stream && !!eye")
    waitFor("The board is found", "found")
    js("document.getElementById('new').click()")
    waitFor("The closer color is White", "started && near === 'w'")
    waitFor("Stockfish plays the first move", "game.history().length === 1")
    val audio = phone.getSystemService(android.media.AudioManager::class.java)
    js("Glasses.speak('Testing the voice of the chess app', true)")
    var heard = false
    repeat(200) {
      heard = heard || audio.isMusicActive
      if (!heard) Thread.sleep(100)
    }
    if (heard) println("OK: The phone speaks") else fail("No sound. The page says: " + js("document.getElementById('say').innerText"))
    repeat(5) {
      js("document.getElementById('camera').click()")
      waitFor("The glasses turn off", "!stream")
      js("document.getElementById('camera').click()")
      waitFor("The glasses turn on again", "!!stream && !!eye")
    }
    app.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
    waitFor("Leaving the app turns the glasses off", "!stream")
    app.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
    js("document.getElementById('camera').click()")
    waitFor("The glasses turn on after coming back", "!!stream && !!eye")
    waitFor("The board is found again", "found")
    js("document.getElementById('sync').click()")
    waitFor("Check board reads the pieces", "!!setup && Object.keys(setup).length === 32")
    repeat(4) {
      app.recreate()
      waitFor("Stockfish is ready after a restart", "typeof ready !== 'undefined' && ready")
      js("document.getElementById('camera').click()")
      waitFor("The glasses turn on after a restart", "!!stream && !!eye")
    }
    app.close()
    kit.disable()
  }
}
