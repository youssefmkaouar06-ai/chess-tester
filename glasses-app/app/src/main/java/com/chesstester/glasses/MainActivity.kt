package com.chesstester.glasses

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Bundle
import android.util.Base64
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.lifecycleScope
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Shows the chess page and gives it the glasses' camera. */
class MainActivity : ComponentActivity() {
  private lateinit var web: WebView
  private lateinit var voice: PhoneVoice
  private val selector: DeviceSelector by lazy { AutoDeviceSelector() }

  private var connecting: Job? = null
  private var session: DeviceSession? = null
  private var camera: Camera? = null
  private val jobs = mutableListOf<Job>()
  private val busy = AtomicBoolean(false)

  private var bluetoothAnswer: CompletableDeferred<Boolean>? = null
  private val askBluetooth =
      registerForActivityResult(RequestPermission()) { bluetoothAnswer?.complete(it) }

  private var cameraAnswer: CompletableDeferred<Boolean>? = null
  private val askCamera =
      registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
        cameraAnswer?.complete(
            result.getOrDefault(PermissionStatus.Denied) == PermissionStatus.Granted
        )
      }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    window.statusBarColor = Color.rgb(20, 33, 29)
    voice = PhoneVoice(this) { tell("Sound only plays from the phone's speaker. The move is on the screen.") }
    web = WebView(this)
    web.setBackgroundColor(Color.rgb(20, 33, 29))
    web.settings.javaScriptEnabled = true
    web.settings.domStorageEnabled = true
    web.webViewClient =
        object : WebViewClient() {
          // Only the chess page may use the glasses.
          override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
              request.url.host != HOST

          // If Android shuts the page down, open it again instead of closing the app.
          override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            disconnect()
            recreate()
            return true
          }
        }
    web.addJavascriptInterface(Bridge(), "Glasses")
    setContentView(web)
    web.loadUrl(PAGE)
  }

  /** What the page can ask the app to do. */
  private inner class Bridge {
    @JavascriptInterface
    fun start() = runOnUiThread { connect() }

    @JavascriptInterface
    fun stop() = runOnUiThread { disconnect() }

    @JavascriptInterface
    fun speak(text: String, interrupt: Boolean) = runOnUiThread { voice.say(text, interrupt) }
  }

  private fun call(name: String, text: String) {
    web.evaluateJavascript("window.$name && $name(${JSONObject.quote(text)})", null)
  }

  private fun tell(text: String) = call("glassesStatus", text)

  private fun fail(text: String) {
    disconnect()
    call("glassesStopped", text)
  }

  // ---- Connecting ----

  private fun connect() {
    if (connecting?.isActive == true || session != null) return
    connecting = lifecycleScope.launch {
      if (checkSelfPermission(BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
        val answer = CompletableDeferred<Boolean>().also { bluetoothAnswer = it }
        askBluetooth.launch(BLUETOOTH_CONNECT)
        if (!answer.await()) return@launch fail("Allow Nearby devices so the app can reach your glasses.")
      }
      Wearables.initialize(this@MainActivity)

      val state =
          withTimeoutOrNull(8_000) {
            Wearables.registrationState.first {
              it == RegistrationState.REGISTERED || it == RegistrationState.AVAILABLE
            }
          }
      if (state == null) {
        return@launch fail("Meta AI did not answer. Check it is installed, signed in, and has Developer Mode on.")
      }
      if (state != RegistrationState.REGISTERED) {
        tell("Approve Chess Glasses in the Meta AI app.")
        Wearables.startRegistration(this@MainActivity)
        val approved =
            withTimeoutOrNull(120_000) {
              Wearables.registrationState.first { it == RegistrationState.REGISTERED }
            }
        if (approved == null) {
          return@launch fail("Not approved in Meta AI. Turn on Developer Mode there, then try again.")
        }
      }

      tell("Looking for your glasses. Unfold them and put them on.")
      val device = withTimeoutOrNull(20_000) { selector.activeDeviceFlow().first { it != null } }
      if (device == null) {
        return@launch fail("No glasses found. Put them on, check they are connected in Meta AI, then try again.")
      }

      var allowed = false
      Wearables.checkPermissionStatus(Permission.CAMERA).onSuccess {
        allowed = it == PermissionStatus.Granted
      }
      if (!allowed) {
        tell("Allow the camera in the Meta AI app.")
        val answer = CompletableDeferred<Boolean>().also { cameraAnswer = it }
        askCamera.launch(Permission.CAMERA)
        if (!answer.await()) return@launch fail("The glasses' camera was not allowed.")
      }

      tell("Starting the glasses' camera...")
      Wearables.createSession(selector)
          .onSuccess { open(it) }
          .onFailure { error, _ -> fail(error.description) }
    }
  }

  private fun open(created: DeviceSession) {
    session = created
    jobs += lifecycleScope.launch { created.errors.collect { tell(it.description) } }
    jobs += lifecycleScope.launch {
      created.state.collect { state ->
        if (session !== created) return@collect
        if (state == DeviceSessionState.STARTED && camera == null) addEyes(created)
        if (state == DeviceSessionState.STOPPED) fail("The glasses disconnected. Connect them again.")
      }
    }
    created.start()
  }

  private fun addEyes(current: DeviceSession) {
    // Few, sharp pictures suit a chessboard better than smooth video.
    current
        .addCamera(StreamConfiguration(videoQuality = VideoQuality.HIGH, frameRate = 7))
        .onSuccess { added ->
          camera = added
          jobs += lifecycleScope.launch(Dispatchers.Default) {
            added.stream.videoStream.collect { show(it) }
          }
          jobs += lifecycleScope.launch { added.stream.errorStream.collect { tell(it.description) } }
          added.stream.start().onFailure { error, _ -> fail(error.description) }
        }
        .onFailure { error, _ -> fail(error.description) }
  }

  private fun disconnect() {
    connecting?.cancel()
    connecting = null
    jobs.forEach { it.cancel() }
    jobs.clear()
    val oldCamera = camera
    val oldSession = session
    camera = null
    session = null
    oldCamera?.stop()
    oldSession?.stop()
    busy.set(false)
    voice.stop()
  }

  // ---- Pictures ----

  private suspend fun show(frame: VideoFrame) {
    if (!busy.compareAndSet(false, true)) return // the page is still working on the last one
    val jpeg = toJpeg(frame)
    if (jpeg == null) {
      busy.set(false)
      return
    }
    val text = Base64.encodeToString(jpeg, Base64.NO_WRAP)
    withContext(Dispatchers.Main) {
      web.evaluateJavascript("window.glassesFrame && glassesFrame('data:image/jpeg;base64,$text')") {
        busy.set(false)
      }
    }
  }

  private fun toJpeg(frame: VideoFrame): ByteArray? {
    val width = frame.width
    val height = frame.height
    val size = width * height
    val buffer = frame.buffer.duplicate()
    val from = ByteArray(buffer.remaining())
    buffer.get(from)
    if (size == 0 || from.size < size * 3 / 2) return null
    // The brightness comes first, then the two color parts, which Android wants mixed together.
    val to = ByteArray(size * 3 / 2)
    System.arraycopy(from, 0, to, 0, size)
    val quarter = size / 4
    for (i in 0 until quarter) {
      to[size + 2 * i] = from[size + quarter + i]
      to[size + 2 * i + 1] = from[size + i]
    }
    val out = ByteArrayOutputStream()
    YuvImage(to, ImageFormat.NV21, width, height, null)
        .compressToJpeg(Rect(0, 0, width, height), 88, out)
    return out.toByteArray()
  }

  // The app only works while it is open on the screen.
  override fun onStop() {
    if (session != null) fail("Paused, because the app was not on the screen. Connect the glasses again.")
    super.onStop()
  }

  override fun onDestroy() {
    disconnect()
    voice.close()
    web.destroy()
    super.onDestroy()
  }

  private companion object {
    const val HOST = "youssefmkaouar06-ai.github.io"
    const val PAGE = "https://$HOST/chess-tester/?app=1"
  }
}
