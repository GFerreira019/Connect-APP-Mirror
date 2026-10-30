package com.atgbconnect.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Spanned
import android.text.SpannableStringBuilder
import android.text.style.ImageSpan
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val ERP_URL = "https://atgbconnect.com.br/"

        // Página mantida em cache pelo service worker do timesheet e funcional offline
        private const val TIMESHEET_OFFLINE_URL = "https://timesheet.atgbconnect.com.br/apontamentos/novo"
        private const val HOST_TIMESHEET = "timesheet.atgbconnect.com.br"

        // Na abertura, depois deste tempo sem resposta do teste de conexão, aparece o botão "Usar modo offline"
        private const val REVELAR_OFFLINE_MS = 3_000L

        // Página sem nenhum avanço de carregamento por este tempo: avisa em vez de deixar a tela parada.
        // Com pouco sinal uma página pode demorar, por isso o prazo é folgado e o colaborador escolhe esperar mais.
        private const val VIGIA_MS = 15_000L
        private const val VIGIA_EXTRA_MS = 30_000L

        // A partir deste avanço o WebView já tem conteúdo para mostrar: some a tela de carregamento do app
        private const val PROGRESSO_VISIVEL = 70
    }

    private lateinit var webView: WebView
    private lateinit var overlayCarregando: View
    private lateinit var textoCarregando: TextView
    private lateinit var botaoCarregandoOffline: Button
    private lateinit var overlayAviso: View
    private lateinit var avisoTitulo: TextView
    private lateinit var avisoMensagem: TextView
    private lateinit var avisoPrincipal: Button
    private lateinit var avisoSecundario: Button
    private lateinit var faixaOffline: View
    private lateinit var textoFaixaOffline: TextView
    private lateinit var botaoTentarConectar: Button
    private lateinit var containerTelaCheia: FrameLayout

    // Vídeo em tela cheia (WebChromeClient.onShowCustomView): a view do vídeo e o aviso a devolver ao WebView
    private var viewTelaCheia: View? = null
    private var callbackTelaCheia: WebChromeClient.CustomViewCallback? = null

    private val conexaoVm: ConexaoViewModel by viewModels()
    private val controle get() = conexaoVm.controle
    private lateinit var monitor: ConnectionMonitor
    private val ui = Handler(Looper.getMainLooper())

    // O modo offline foi aplicado a ESTA instância do WebView (setNetworkAvailable, cache, service worker)
    private var modoOfflineAplicado = false

    // WebView.setNetworkAvailable desliga a detecção automática de rede do WebView (comportamento do Chromium):
    // depois da primeira chamada, é o app que mantém navigator.onLine em dia, pelo callback de rede
    private var redeGerenciadaPeloApp = false

    // "Tentar conectar" em andamento: a faixa mostra "Conectando…" e o botão fica desabilitado
    private var conectando = false
    private var redeDisponivel = false

    // Marca se o carregamento atual do frame principal falhou. O onPageFinished também é chamado para a
    // página de erro do WebView; sem essa marca, o aviso de erro seria apagado logo após aparecer.
    private var erroNoCarregamentoAtual = false
    private var ultimaUrlComErro: String? = null
    private var ultimoProgresso = 0

    private val revelarOfflineRunnable = Runnable {
        textoCarregando.setText(R.string.conexao_lenta_aguardando)
        botaoCarregandoOffline.visibility = View.VISIBLE
    }
    private val vigiaRunnable = Runnable { aoVigiaEstourar() }

    private val apkInstaller by lazy { ApkInstaller(this) }

    // Só consulta atualização com a abertura decidida e online: em modo offline ou com a conexão em dúvida a
    // consulta só competiria com o carregamento da página
    private val updateChecker by lazy {
        UpdateChecker(this, apkInstaller) { conexaoVm.aberturaConcluida && !modoOfflineAplicado }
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
        overlayCarregando = findViewById(R.id.overlay_carregando)
        textoCarregando = findViewById(R.id.texto_carregando)
        botaoCarregandoOffline = findViewById(R.id.botao_carregando_offline)
        overlayAviso = findViewById(R.id.overlay_aviso)
        avisoTitulo = findViewById(R.id.aviso_titulo)
        avisoMensagem = findViewById(R.id.aviso_mensagem)
        avisoPrincipal = findViewById(R.id.aviso_botao_principal)
        avisoSecundario = findViewById(R.id.aviso_botao_secundario)
        faixaOffline = findViewById(R.id.faixa_offline)
        textoFaixaOffline = findViewById(R.id.texto_faixa_offline)
        botaoTentarConectar = findViewById(R.id.botao_tentar_conectar)
        containerTelaCheia = findViewById(R.id.container_tela_cheia)

        // Fundo escuro no WebView: sem flash branco enquanto a página não pinta
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.fundo_app))
        ajustarFaixaParaEntalhe()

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

        // Registrar as interfaces JavaScript para o WebView
        webView.addJavascriptInterface(WebAppInterface(), "AndroidFCM")
        webView.addJavascriptInterface(ConexaoInterface(), "AndroidConexao")

        // Sem WebChromeClient o WebView ignora alert()/confirm(); o timesheet usa alert() para avisar
        // que o apontamento foi salvo offline / sincronizado.
        // Também repassa o pedido de geolocalização do site (navigator.geolocation) ao Android: sem isso o
        // WebView nega o GPS e o apontamento segue sem latitude/longitude.
        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                if (origin == null || callback == null) return

                // Só libera a localização para o próprio sistema, nunca para páginas de terceiros
                val host = Uri.parse(origin).host.orEmpty()
                if (host != "atgbconnect.com.br" && !host.endsWith(".atgbconnect.com.br")) {
                    callback.invoke(origin, false, false)
                    return
                }

                if (temPermissaoDeLocalizacao()) {
                    callback.invoke(origin, true, false)
                } else {
                    // Guarda o pedido e responde ao site quando o usuário decidir no diálogo do Android
                    geolocalizacaoOrigem = origin
                    geolocalizacaoCallback = callback
                    locationPermissionLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                }
            }

            // O vigia só dispara quando o carregamento PARA de avançar; cada avanço renova o prazo
            // Sem estes dois métodos o botão de tela cheia do vídeo (YouTube no treinamento) não faz nada no WebView
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                // Já existe um vídeo em tela cheia: recusa o novo
                if (viewTelaCheia != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                viewTelaCheia = view
                callbackTelaCheia = callback
                containerTelaCheia.addView(
                    view,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
                containerTelaCheia.visibility = View.VISIBLE
                // Tela acesa enquanto o vídeo toca em tela cheia
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            override fun onHideCustomView() {
                fecharTelaCheia()
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (newProgress >= 100) {
                    cancelarVigia()
                } else if (newProgress > ultimoProgresso) {
                    iniciarVigia(VIGIA_MS)
                }
                ultimoProgresso = newProgress

                if (newProgress >= PROGRESSO_VISIVEL && !erroNoCarregamentoAtual && conexaoVm.aberturaConcluida) {
                    esconderCarregando()
                }
            }
        }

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
                    Log.w(TAG, "Sem app para abrir o download", e)
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            // Links do Google Maps (histórico de apontamentos) e esquemas que não são http/https (intent:, geo:,
            // tel:, whatsapp:...) abrem no app do Android. Dentro do WebView o Maps redireciona para intent://,
            // o WebView não entende o esquema e dá erro na navegação principal.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                if (deveAbrirForaDoApp(uri)) {
                    abrirForaDoApp(uri)
                    return true
                }

                // No modo offline só o timesheet funciona (o ERP e o resto da internet não abrem): avisa em
                // vez de deixar a navegação pendurada
                if (modoOfflineAplicado && uri.host?.lowercase() != HOST_TIMESHEET) {
                    mostrarAvisoSoParaOnline()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                ultimoProgresso = 0
                iniciarVigia(VIGIA_MS)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return

                // Esquema desconhecido não é falha de rede
                if (error?.errorCode == ERROR_UNSUPPORTED_SCHEME) return

                erroNoCarregamentoAtual = true
                ultimaUrlComErro = request.url.toString()
                cancelarVigia()
                mostrarErroDeCarregamento()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                cancelarVigia()

                // Carregou de verdade: some qualquer aviso de lentidão que ainda estivesse na tela
                if (!erroNoCarregamentoAtual && conexaoVm.aberturaConcluida) {
                    esconderCarregando()
                    esconderAviso()
                }
                erroNoCarregamentoAtual = false

                // Página do timesheet carregada = login JIT concluído e cookies emitidos: grava em disco já
                if (url?.contains(HOST_TIMESHEET) == true) {
                    CookieManager.getInstance().flush()
                    if (modoOfflineAplicado) avisarServiceWorker(true)
                }

                // 1. Obtenção do token diretamente no evento de carregamento concluído
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (!task.isSuccessful) {
                        Log.w(TAG, "Falha ao obter token FCM", task.exception)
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
                when {
                    // Voltar sai da tela cheia do vídeo antes de qualquer outra coisa
                    viewTelaCheia != null -> fecharTelaCheia()
                    // Voltar fecha o aviso (equivale a "aguardar mais" quando era o vigia de lentidão)
                    overlayAviso.visibility == View.VISIBLE -> {
                        esconderAviso()
                        if (!modoOfflineAplicado) iniciarVigia(VIGIA_EXTRA_MS)
                    }
                    // Ainda na tela de carregamento da abertura: sair do app
                    overlayCarregando.visibility == View.VISIBLE -> finish()
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        botaoCarregandoOffline.setOnClickListener { escolherOfflineManual() }

        monitor = ConnectionMonitor(this)
        monitor.observarRede { disponivel -> aoMudarRede(disponivel) }

        if (conexaoVm.aberturaConcluida) {
            restaurarAposRecriacao()
        } else {
            iniciarAbertura()
        }

        // Solicitar permissão de notificações no Android 13+
        askNotificationPermission()
    }

    // ── Abertura: mede a conexão real antes de decidir o que carregar ──────────────────────────────────

    private fun iniciarAbertura() {
        mostrarCarregando(getString(R.string.conexao_verificando), permitirOffline = true)
        monitor.medir { estado, _ -> aoMedirAbertura(estado) }
    }

    private fun aoMedirAbertura(estado: EstadoConexao) {
        if (isFinishing || isDestroyed) return
        when (controle.aoAbrir(estado)) {
            DecisaoAbertura.ABRIR_ONLINE -> carregarOnline()
            DecisaoAbertura.ABRIR_OFFLINE -> {
                Toast.makeText(this, R.string.conexao_sem_conexao_aviso, Toast.LENGTH_LONG).show()
                entrarModoOffline()
            }
            DecisaoAbertura.PERGUNTAR -> perguntarConexaoInstavel(
                textoAguardar = R.string.conexao_aguardar_online,
                textoOffline = R.string.conexao_usar_offline,
                aoAguardar = {
                    controle.escolherAguardarOnline()
                    carregarOnline()
                },
                aoOffline = {
                    controle.escolherOffline()
                    entrarModoOffline()
                }
            )
        }
    }

    // Activity recriada (ex.: mudança de tema): o WebView é novo, mas a escolha do colaborador continua valendo
    private fun restaurarAposRecriacao() {
        if (controle.offlineForcado) entrarModoOffline() else carregarOnline()
    }

    private fun carregarOnline() {
        conexaoVm.aberturaConcluida = true
        modoOfflineAplicado = false
        webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
        esconderFaixaOffline()
        esconderAviso()
        mostrarCarregando(getString(R.string.conexao_carregando), permitirOffline = true)
        webView.loadUrl(ERP_URL)
        updateChecker.verificarSeNecessario()
    }

    // ── Modo offline forçado ───────────────────────────────────────────────────────────────────────────

    /**
     * O app não consegue (nem deve) desligar a internet do aparelho. O modo offline é uma simulação só para o
     * WebView: navigator.onLine passa a ser falso (o sistema já trata isso como o modo avião, que funciona bem),
     * o service worker responde só do cache e páginas que exigem internet são bloqueadas com um aviso.
     */
    private fun entrarModoOffline() {
        fecharTelaCheia()
        conexaoVm.aberturaConcluida = true
        modoOfflineAplicado = true
        cancelarVigia()
        esconderAviso()
        redeGerenciadaPeloApp = true
        webView.setNetworkAvailable(false)
        webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
        mostrarFaixaOffline()

        if (!temSessaoDoTimesheet()) {
            esconderCarregando()
            mostrarAvisoPrimeiroAcesso()
            return
        }

        mostrarCarregando(getString(R.string.conexao_carregando), permitirOffline = false)
        webView.loadUrl(TIMESHEET_OFFLINE_URL)
    }

    private fun escolherOfflineManual() {
        monitor.cancelar()
        webView.stopLoading()
        controle.escolherOffline()
        entrarModoOffline()
    }

    /** "Tentar conectar": refaz o teste de conexão. Só sai do modo offline quando a conexão está boa. */
    private fun acaoTentarConectar() {
        if (conectando) return
        conectando = true
        esconderAviso()
        botaoTentarConectar.isEnabled = false
        definirTextoDaFaixa(R.string.conexao_conectando)

        monitor.medir { estado, _ ->
            conectando = false
            botaoTentarConectar.isEnabled = true
            atualizarTextoDaFaixa()
            if (isFinishing || isDestroyed) return@medir

            when (controle.aoTentarConectar(estado)) {
                DecisaoReconexao.VOLTAR_ONLINE -> sairDoModoOffline()
                DecisaoReconexao.PERGUNTAR -> perguntarConexaoInstavel(
                    textoAguardar = R.string.conexao_aguardar_online,
                    textoOffline = R.string.conexao_continuar_offline,
                    aoAguardar = {
                        controle.escolherAguardarOnline()
                        sairDoModoOffline()
                    },
                    aoOffline = { /* continua no modo offline */ }
                )
                DecisaoReconexao.CONTINUAR_OFFLINE -> {
                    Toast.makeText(this, R.string.conexao_ainda_sem, Toast.LENGTH_SHORT).show()
                    // Primeiro acesso sem sessão: o aviso volta, pois não há página para mostrar
                    if (!temSessaoDoTimesheet()) mostrarAvisoPrimeiroAcesso()
                }
            }
        }
    }

    private fun sairDoModoOffline() {
        modoOfflineAplicado = false
        webView.setNetworkAvailable(true)
        webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
        avisarServiceWorker(false)
        esconderFaixaOffline()
        esconderAviso()

        // Dá tempo de o service worker receber o fim do modo offline antes de recarregar a página
        val atual = webView.url
        mostrarCarregando(getString(R.string.conexao_carregando), permitirOffline = true)
        ui.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (atual != null && Uri.parse(atual).host?.lowercase() == HOST_TIMESHEET) {
                webView.reload()
            } else {
                webView.loadUrl(ERP_URL)
            }
            updateChecker.verificarSeNecessario()
        }, 400L)
    }

    // O site também reage a navigator.onLine, mas a mensagem direta garante o service worker no estado certo
    // logo na primeira página
    private fun avisarServiceWorker(ativo: Boolean) {
        val js = """
            (function() {
                try {
                    if (!navigator.serviceWorker) return;
                    navigator.serviceWorker.ready.then(function(registro) {
                        var alvo = registro.active || navigator.serviceWorker.controller;
                        if (alvo) alvo.postMessage({ tipo: 'modo-offline', ativo: $ativo });
                    });
                } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // Sem nenhum cookie do timesheet o aparelho nunca entrou no sistema: o modo offline não tem o que mostrar
    private fun temSessaoDoTimesheet(): Boolean =
        !CookieManager.getInstance().getCookie("https://$HOST_TIMESHEET").isNullOrBlank()

    private fun aoMudarRede(disponivel: Boolean) {
        redeDisponivel = disponivel
        atualizarTextoDaFaixa()
        // Fora do modo offline forçado, o WebView segue a rede real (navigator.onLine e os eventos online/offline
        // que o sistema usa para sincronizar a fila), já que a detecção automática dele foi desligada
        if (redeGerenciadaPeloApp && !modoOfflineAplicado) webView.setNetworkAvailable(disponivel)
    }

    // Só uma dica visual: o modo nunca muda sozinho
    private fun atualizarTextoDaFaixa() {
        if (conectando) return
        // Sem rede nenhuma = "Indisponível". Com rede, mas em modo offline porque o servidor não respondeu direito
        // (sinal fraco, Wi-Fi sem internet) = "Instável"
        definirTextoDaFaixa(
            if (redeDisponivel) R.string.conexao_faixa_offline_instavel else R.string.conexao_faixa_offline_indisponivel
        )
    }

    // ── Vigia de carregamento (modo online) ────────────────────────────────────────────────────────────

    private fun iniciarVigia(prazoMs: Long) {
        ui.removeCallbacks(vigiaRunnable)
        if (!modoOfflineAplicado) ui.postDelayed(vigiaRunnable, prazoMs)
    }

    private fun cancelarVigia() {
        ui.removeCallbacks(vigiaRunnable)
    }

    private fun aoVigiaEstourar() {
        if (modoOfflineAplicado || isFinishing || isDestroyed) return
        esconderCarregando()
        mostrarAviso(
            titulo = R.string.conexao_devagar_titulo,
            mensagem = R.string.conexao_devagar_mensagem,
            principal = R.string.conexao_aguardar_mais,
            aoPrincipal = {
                esconderAviso()
                iniciarVigia(VIGIA_EXTRA_MS)
            },
            secundario = R.string.conexao_usar_offline,
            aoSecundario = { escolherOfflineManual() }
        )
    }

    private fun mostrarErroDeCarregamento() {
        esconderCarregando()
        if (modoOfflineAplicado) {
            // Sem a página guardada no aparelho (nunca aberta com internet): só resta conectar
            mostrarAvisoPrimeiroAcesso()
            return
        }
        mostrarAviso(
            titulo = R.string.conexao_erro_titulo,
            mensagem = R.string.conexao_erro_mensagem,
            principal = R.string.conexao_tentar_de_novo,
            aoPrincipal = {
                esconderAviso()
                mostrarCarregando(getString(R.string.conexao_carregando), permitirOffline = true)
                erroNoCarregamentoAtual = false
                webView.loadUrl(ultimaUrlComErro ?: ERP_URL)
            },
            secundario = R.string.conexao_usar_offline,
            aoSecundario = { escolherOfflineManual() }
        )
    }

    private fun mostrarAvisoPrimeiroAcesso() {
        mostrarAviso(
            titulo = R.string.conexao_primeiro_acesso_titulo,
            mensagem = R.string.conexao_primeiro_acesso_mensagem,
            principal = R.string.conexao_tentar_conectar,
            aoPrincipal = { acaoTentarConectar() }
        )
    }

    private fun mostrarAvisoSoParaOnline() {
        mostrarAviso(
            titulo = R.string.conexao_erp_titulo,
            mensagem = R.string.conexao_erp_mensagem,
            principal = R.string.conexao_tentar_conectar,
            aoPrincipal = { acaoTentarConectar() },
            secundario = R.string.conexao_continuar_offline,
            aoSecundario = { esconderAviso() }
        )
    }

    // ── Peças da interface ─────────────────────────────────────────────────────────────────────────────

    private fun mostrarCarregando(texto: String, permitirOffline: Boolean) {
        ui.removeCallbacks(revelarOfflineRunnable)
        overlayCarregando.visibility = View.VISIBLE
        textoCarregando.text = texto
        botaoCarregandoOffline.visibility = View.GONE
        if (permitirOffline) ui.postDelayed(revelarOfflineRunnable, REVELAR_OFFLINE_MS)
    }

    private fun esconderCarregando() {
        ui.removeCallbacks(revelarOfflineRunnable)
        overlayCarregando.visibility = View.GONE
    }

    private fun mostrarAviso(
        titulo: Int,
        mensagem: Int,
        principal: Int,
        aoPrincipal: () -> Unit,
        secundario: Int? = null,
        aoSecundario: (() -> Unit)? = null
    ) {
        avisoTitulo.setText(titulo)
        avisoMensagem.setText(mensagem)
        avisoPrincipal.setText(principal)
        avisoPrincipal.setOnClickListener { aoPrincipal() }
        if (secundario != null && aoSecundario != null) {
            avisoSecundario.setText(secundario)
            avisoSecundario.setOnClickListener { aoSecundario() }
            avisoSecundario.visibility = View.VISIBLE
        } else {
            avisoSecundario.visibility = View.GONE
        }
        overlayAviso.visibility = View.VISIBLE
    }

    private fun esconderAviso() {
        overlayAviso.visibility = View.GONE
    }

    private fun mostrarFaixaOffline() {
        redeDisponivel = monitor.temRedeAtiva()
        atualizarTextoDaFaixa()
        botaoTentarConectar.setOnClickListener { acaoTentarConectar() }
        faixaOffline.visibility = View.VISIBLE
        ViewCompat.requestApplyInsets(faixaOffline)
    }

    private fun esconderFaixaOffline() {
        faixaOffline.visibility = View.GONE
    }

    // Texto da faixa com o ícone de "sem rede" colado ao fim dele (um ImageSpan, e não drawableEnd, que ficaria
    // na ponta direita do campo, longe do texto quando ele é curto)
    private fun definirTextoDaFaixa(texto: Int) {
        val icone = ContextCompat.getDrawable(this, R.drawable.ic_sem_rede)?.mutate()
        val construtor = SpannableStringBuilder(getString(texto))
        if (icone != null) {
            icone.setTint(ContextCompat.getColor(this, R.color.alerta_texto))
            val lado = (16 * resources.displayMetrics.density).toInt()
            icone.setBounds(0, 0, lado, lado)
            construtor.append("  ")
            construtor.setSpan(ImageSpan(icone, ImageSpan.ALIGN_CENTER), construtor.length - 1, construtor.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        textoFaixaOffline.text = construtor
    }

    // Com a barra de status escondida, o entalhe da tela (se houver) ainda pode cobrir o texto da faixa
    private fun ajustarFaixaParaEntalhe() {
        val paddingBase = faixaOffline.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(faixaOffline) { view, insets ->
            val areas = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingLeft, paddingBase + areas.top, view.paddingRight, view.paddingBottom)
            insets
        }
    }

    private fun perguntarConexaoInstavel(
        textoAguardar: Int,
        textoOffline: Int,
        aoAguardar: () -> Unit,
        aoOffline: () -> Unit
    ) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(R.string.conexao_instavel_titulo)
            .setMessage(R.string.conexao_instavel_mensagem)
            .setCancelable(false)
            // O modo offline fica como botão principal: é o caminho que não trava com sinal ruim
            .setPositiveButton(textoOffline) { _, _ -> aoOffline() }
            .setNegativeButton(textoAguardar) { _, _ -> aoAguardar() }
            .show()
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
                    Log.w(TAG, "Falha ao obter token", task.exception)
                    return@addOnCompleteListener
                }
                val token = task.result
                Log.d(TAG, "Token solicitado pelo JS: $token")

                // Envia o token de volta para o JavaScript do WebView
                runOnUiThread {
                    webView.loadUrl("javascript:receiveFcmToken('$token')")
                }
            }
        }
    }

    /**
     * Estado da conexão para o site (window.AndroidConexao). O site usa a existência desta interface para não
     * duplicar a faixa de "Conexão instável / Sem conexão" dentro do app.
     */
    inner class ConexaoInterface {
        // Chamados pelo JavaScript da página; o IDE não enxerga esse uso
        @Suppress("unused")
        @JavascriptInterface
        fun estado(): String = controle.estadoParaSite()

        @Suppress("unused")
        @JavascriptInterface
        fun tentarConectar() {
            runOnUiThread { if (modoOfflineAplicado) acaoTentarConectar() }
        }
    }

    // Primeiro acesso do dia (ou volta ao app em outro dia): verifica se há atualização publicada
    override fun onResume() {
        super.onResume()
        apkInstaller.aoRetomar()
        updateChecker.verificarSeNecessario()
    }

    /** Sai da tela cheia do vídeo e devolve a view ao WebView (idempotente). */
    private fun fecharTelaCheia() {
        val view = viewTelaCheia ?: return
        viewTelaCheia = null
        containerTelaCheia.removeView(view)
        containerTelaCheia.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        callbackTelaCheia?.onCustomViewHidden()
        callbackTelaCheia = null
    }

    override fun onDestroy() {
        fecharTelaCheia()
        monitor.cancelar()
        monitor.pararDeObservar()
        ui.removeCallbacksAndMessages(null)
        apkInstaller.liberar()
        super.onDestroy()
    }

    // App minimizado/pausado: grava os cookies em disco, pois o Android pode matar o processo em seguida
    override fun onPause() {
        fecharTelaCheia()
        super.onPause()
        CookieManager.getInstance().flush()
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            Log.d(TAG, "Permissão de notificação concedida")
        } else {
            Toast.makeText(this, "Permissões de notificação negadas", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deveAbrirForaDoApp(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return true

        val host = uri.host?.lowercase().orEmpty()
        val caminho = uri.path.orEmpty()
        return host == "maps.google.com" ||
            host == "maps.app.goo.gl" ||
            ((host == "www.google.com" || host == "google.com") && caminho.startsWith("/maps"))
    }

    private fun abrirForaDoApp(uri: Uri) {
        try {
            val intent = if (uri.scheme.equals("intent", ignoreCase = true)) {
                // Formato intent:// gerado por sites: só aceita o que é aberto por link (BROWSABLE) e sem
                // componente explícito, para uma página não conseguir acionar telas internas de outros apps
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                }
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Nenhum app para abrir $uri", e)
            Toast.makeText(this, "Não foi possível abrir o link", Toast.LENGTH_SHORT).show()
        }
    }

    // Pedido de geolocalização do site aguardando a resposta do diálogo de permissão do Android
    private var geolocalizacaoOrigem: String? = null
    private var geolocalizacaoCallback: GeolocationPermissions.Callback? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { resultado ->
        val concedida = resultado.values.any { it }
        geolocalizacaoOrigem?.let { origem -> geolocalizacaoCallback?.invoke(origem, concedida, false) }
        geolocalizacaoOrigem = null
        geolocalizacaoCallback = null

        if (!concedida) {
            Toast.makeText(this, "Sem permissão de localização, os apontamentos seguem sem coordenadas", Toast.LENGTH_LONG).show()
        }
    }

    private fun temPermissaoDeLocalizacao(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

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
