package com.atgbconnect.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : AppCompatActivity() {

    companion object {
        private const val ERP_URL = "https://atgbconnect.com.br/"

        // Página mantida em cache pelo service worker do timesheet e funcional offline
        private const val TIMESHEET_OFFLINE_URL = "https://timesheet.atgbconnect.com.br/apontamentos/novo"
    }

    private lateinit var webView: WebView

    // Fallback para o timesheet: no máximo uma tentativa por falha (evita loop de recarga)
    private var fallbackParaTimesheetTentado = false

    // Marca se o carregamento atual do frame principal falhou. O onPageFinished também é chamado para a
    // página de erro do WebView; sem essa marca, a flag de fallback seria zerada logo após a falha.
    private var erroNoCarregamentoAtual = false

    private val apkInstaller by lazy { ApkInstaller(this) }
    private val updateChecker by lazy { UpdateChecker(this, apkInstaller) }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())

        webView = findViewById(R.id.webview)

        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
        }

        // Aceita e persiste os cookies do WebView (sessão e "remember me" emitidos pelo Laravel no login JIT)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        // Registrar a interface JavaScript para o WebView
        webView.addJavascriptInterface(WebAppInterface(), "AndroidFCM")

        // Sem WebChromeClient o WebView ignora alert()/confirm(); o timesheet usa alert() para avisar
        // que o apontamento foi salvo offline / sincronizado
        webView.webChromeClient = WebChromeClient()

        // Downloads iniciados pelo WebView (ex.: botões da página /app do timesheet). Sem este listener o WebView
        // ignora links com Content-Disposition: attachment. APKs são baixados e instalados pelo ApkInstaller;
        // qualquer outro arquivo vai para o navegador do celular.
        apkInstaller.registrar()
        webView.setDownloadListener { url, userAgent, _, mimeType, _ ->
            if (mimeType == ApkInstaller.APK_MIME || url.contains("/app/download/")) {
                apkInstaller.baixar(url, userAgent)
            } else {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    Log.w("MainActivity", "Sem app para abrir o download", e)
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return false 
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return

                erroNoCarregamentoAtual = true

                // Online na checagem, mas o carregamento falhou (sinal fraco, DNS, conexão instável):
                // cai para a página offline do timesheet. Não refaz o fallback se quem falhou foi ela mesma
                // (ex.: nunca visitada online neste aparelho, então não está no cache do service worker).
                if (!fallbackParaTimesheetTentado && request.url.toString() != TIMESHEET_OFFLINE_URL) {
                    fallbackParaTimesheetTentado = true
                    view?.loadUrl(TIMESHEET_OFFLINE_URL)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)

                // Só libera uma nova tentativa de fallback quando uma página carregou de verdade
                // (este método também é chamado para a página de erro do WebView)
                if (!erroNoCarregamentoAtual) {
                    fallbackParaTimesheetTentado = false
                }
                erroNoCarregamentoAtual = false

                // Página do timesheet carregada = login JIT concluído e cookies emitidos: grava em disco já
                if (url?.contains("timesheet.atgbconnect.com.br") == true) {
                    CookieManager.getInstance().flush()
                }

                // 1. Obtenção do token diretamente no evento de carregamento concluído
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (!task.isSuccessful) {
                        Log.w("MainActivity", "Falha ao obter token FCM", task.exception)
                        return@addOnCompleteListener
                    }

                    val token = task.result

                    // 2. Garante que a interação com o WebView ocorra na Main UI Thread
                    view?.post {
                        // 3. Injeção robusta com verificação de existência no JavaScript
                        val jsScript = """
                            (function() {
                                if (typeof window.receiveFcmToken === 'function') {
                                    window.receiveFcmToken('$token');
                                    console.log('✅ [Android]: FCM Token injetado com sucesso.');
                                } else {
                                    console.error('❌ ERRO [Android]: A função window.receiveFcmToken não existe na página!');
                                }
                            })();
                        """.trimIndent()

                        view.evaluateJavascript(jsScript, null)
                    }
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        // Sem internet, abre direto a página offline do timesheet (o ERP não funciona offline)
        webView.loadUrl(if (isOnline()) ERP_URL else TIMESHEET_OFFLINE_URL)

        // Solicitar permissão de notificações no Android 13+
        askNotificationPermission()
    }

    /**
     * Interface para comunicação entre JavaScript e Código Nativo
     */
    inner class WebAppInterface {
        // Chamado pelo JavaScript da página (window.AndroidFCM.getFcmToken()); o IDE não enxerga esse uso
        @Suppress("unused")
        @JavascriptInterface
        fun getFcmToken() {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    Log.w("MainActivity", "Falha ao obter token", task.exception)
                    return@addOnCompleteListener
                }
                val token = task.result
                Log.d("MainActivity", "Token solicitado pelo JS: $token")
                
                // Envia o token de volta para o JavaScript do WebView
                runOnUiThread {
                    webView.loadUrl("javascript:receiveFcmToken('$token')")
                }
            }
        }
    }

    // Primeiro acesso do dia (ou volta ao app em outro dia): verifica se há atualização publicada
    override fun onResume() {
        super.onResume()
        apkInstaller.aoRetomar()
        updateChecker.verificarSeNecessario()
    }

    override fun onDestroy() {
        apkInstaller.liberar()
        super.onDestroy()
    }

    // App minimizado/pausado: grava os cookies em disco, pois o Android pode matar o processo em seguida
    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            Log.d("MainActivity", "Permissão de notificação concedida")
        } else {
            Toast.makeText(this, "Permissões de notificação negadas", Toast.LENGTH_SHORT).show()
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
