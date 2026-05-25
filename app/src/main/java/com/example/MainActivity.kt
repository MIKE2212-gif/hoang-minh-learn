package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import android.content.Context
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
    private var webViewInstance: WebView? = null
    private var tts: TextToSpeech? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "VLearn::BackgroundPlaybackWakeLock"
                )
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(30 * 60 * 1000L /* 30 minutes sleep timeout protection */)
                android.util.Log.d("VLearnWakeLock", "WakeLock acquired successfully")
            }
        } catch (e: Exception) {
            android.util.Log.e("VLearnWakeLock", "Error acquiring wake lock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                android.util.Log.d("VLearnWakeLock", "WakeLock released successfully")
            }
        } catch (e: Exception) {
            android.util.Log.e("VLearnWakeLock", "Error releasing wake lock", e)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Initialize native Text To Speech engine
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MainActivity", "Error launching native tts initialization", e)
        }
        
        // Request audio recording permission for pronunciation checking
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        factory = { context ->
                            object : WebView(context) {
                                override fun onWindowVisibilityChanged(visibility: Int) {
                                    // Ignore INVISIBLE/GONE updates when screen locks or app is backgrounded
                                    // This prevents the WebView engine from pausing media or script timers.
                                    if (visibility != INVISIBLE && visibility != GONE) {
                                        super.onWindowVisibilityChanged(visibility)
                                    }
                                }
                            }.apply {
                                webViewInstance = this
                                addJavascriptInterface(WebAppInterface(), "AndroidSpeechBridge")

                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                
                                // Prevent flickering on loading, matching #0F0E13 dark theme background
                                setBackgroundColor(Color.parseColor("#0F0E13"))
                                
                                // WebView Client Settings
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        url: String?
                                    ): Boolean {
                                        // Allow all URLs to be loaded inside the WebView
                                        return false
                                    }
                                }

                                // Handle Web Alerts and Consoles cleanly
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                        android.util.Log.d("VLearnWebView", consoleMessage?.message() ?: "")
                                        return true
                                    }

                                    override fun onPermissionRequest(request: PermissionRequest?) {
                                        try {
                                            val resources = request?.resources
                                            if (resources != null) {
                                                request.grant(resources)
                                            }
                                        } catch (e: Exception) {
                                            android.util.Log.e("VLearnWebView", "Error granting WebView web permissions", e)
                                        }
                                    }
                                }

                                // WebView Optimization and Capability Declarations
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    databaseEnabled = true
                                    allowFileAccess = true
                                    allowContentAccess = true
                                    
                                    // Custom caching
                                    cacheMode = WebSettings.LOAD_DEFAULT
                                    
                                    // Let youtube videos play inline automatically without user gesture
                                    mediaPlaybackRequiresUserGesture = false
                                    
                                    // Support responsive screen layout configuration
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                }
                                
                                // Load local compiled immersive learning HTML context
                                loadUrl("file:///android_asset/index.html")
                            }
                        }
                    )
                }
            }
        }
    }

    inner class WebAppInterface {
        private var speechRecognizer: SpeechRecognizer? = null
        private val handler = Handler(Looper.getMainLooper())

        @JavascriptInterface
        fun isSpeechRecognitionAvailable(): Boolean {
            return SpeechRecognizer.isRecognitionAvailable(this@MainActivity)
        }

        @JavascriptInterface
        fun startListening(targetWord: String) {
            handler.post {
                try {
                    if (speechRecognizer != null) {
                        try {
                            speechRecognizer?.destroy()
                        } catch (e: Exception) {}
                    }

                    if (!SpeechRecognizer.isRecognitionAvailable(this@MainActivity)) {
                        webViewInstance?.post {
                            webViewInstance?.evaluateJavascript("javascript:onNativeSpeechError('Hệ thống không hỗ trợ nhận diện giọng nói')", null)
                        }
                        return@post
                    }

                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this@MainActivity)
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    }

                    speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            webViewInstance?.post {
                                webViewInstance?.evaluateJavascript("javascript:onNativeSpeechStarted()", null)
                            }
                        }

                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}

                        override fun onError(error: Int) {
                            val errorName = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Lỗi âm thanh"
                                SpeechRecognizer.ERROR_CLIENT -> "Lỗi client"
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Thiếu quyền truy cập"
                                SpeechRecognizer.ERROR_NETWORK -> "Lỗi kết nối internet/máy chủ"
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Hết thời gian kết nối"
                                SpeechRecognizer.ERROR_NO_MATCH -> "Không nhận diện được từ"
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Hệ thống đang bận"
                                SpeechRecognizer.ERROR_SERVER -> "Lỗi máy chủ"
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Không nghe thấy tiếng nói"
                                else -> "Lỗi không xác định $error"
                            }
                            webViewInstance?.post {
                                webViewInstance?.evaluateJavascript("javascript:onNativeSpeechError('$errorName')", null)
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            if (!matches.isNullOrEmpty()) {
                                val spokenText = matches[0].replace("'", "\\'")
                                webViewInstance?.post {
                                    webViewInstance?.evaluateJavascript("javascript:onNativeSpeechResult('$spokenText')", null)
                                }
                            } else {
                                webViewInstance?.post {
                                    webViewInstance?.evaluateJavascript("javascript:onNativeSpeechError('Không có kết quả')", null)
                                }
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })

                    speechRecognizer?.startListening(intent)
                } catch (e: Exception) {
                    android.util.Log.e("SpeechBridge", "Error during startListening", e)
                    webViewInstance?.post {
                        webViewInstance?.evaluateJavascript("javascript:onNativeSpeechError('Không thể khởi tạo ghi âm: ${e.message}')", null)
                    }
                }
            }
        }

        @JavascriptInterface
        fun stopListening() {
            handler.post {
                try {
                    speechRecognizer?.stopListening()
                } catch (e: Exception) {
                    android.util.Log.e("SpeechBridge", "Error stopping", e)
                }
            }
        }

        @JavascriptInterface
        fun speak(text: String, rate: Float) {
            handler.post {
                try {
                    acquireWakeLock() // Automatically keep CPU awake durings active speak flows
                    tts?.let {
                        it.setSpeechRate(rate)
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                            it.speak(text, TextToSpeech.QUEUE_FLUSH, null, "VLearnTTS")
                        } else {
                            @Suppress("DEPRECATION")
                            it.speak(text, TextToSpeech.QUEUE_FLUSH, null)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SpeechBridge", "Error speaking natively", e)
                }
            }
        }

        @JavascriptInterface
        fun stopSpeaking() {
            handler.post {
                try {
                    tts?.stop()
                    releaseWakeLock()
                } catch (e: Exception) {
                    android.util.Log.e("SpeechBridge", "Error stopping native speech", e)
                }
            }
        }

        @JavascriptInterface
        fun acquireWakeLock() {
            this@MainActivity.acquireWakeLock()
        }

        @JavascriptInterface
        fun releaseWakeLock() {
            this@MainActivity.releaseWakeLock()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseWakeLock()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {}
    }
}
