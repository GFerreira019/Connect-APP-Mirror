package com.atgbconnect.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Habilita o modo "Edge-to-Edge"
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        // Configuração para ocultar as barras de sistema (status e navegação) para tela cheia
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())

        val webView: WebView = findViewById(R.id.webview)
        
        // Configurações da WebView
        webView.settings.apply {
            javaScriptEnabled = true      // Requisito: Ativar JavaScript
            domStorageEnabled = true     // Requisito: Ativar DOM Storage (persistência de dados)
            loadWithOverviewMode = true
            useWideViewPort = true
        }

        // WebViewClient para abrir links dentro do próprio app
        webView.webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                // Retornar false indica que o WebView deve carregar a URL
                return false 
            }
        }

        // Lógica para o botão de voltar: navegar no histórico da WebView antes de sair do app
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

        // URL inicial (conforme solicitado para teste)
        webView.loadUrl("https://atgbconnect.com.br/")
    }
}