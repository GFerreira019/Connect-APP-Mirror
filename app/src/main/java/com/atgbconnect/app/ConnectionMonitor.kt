package com.atgbconnect.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mede a conexão REAL com o servidor do timesheet. Estar conectado ao Wi-Fi ou ao 3G não significa ter internet:
 * com sinal fraco, NET_CAPABILITY_INTERNET continua verdadeira e o WebView ficava esperando sem limite. Por isso
 * a decisão sai de um GET leve em /api/ping (204, sem login nem sessão) e do tempo que ele leva.
 *
 * NET_CAPABILITY_VALIDATED não é usada como veredito: algumas redes corporativas bloqueiam a checagem do Google
 * e ainda assim alcançam o nosso servidor.
 */
class ConnectionMonitor(context: Context) {

    companion object {
        private const val TAG = "ConnectionMonitor"
        const val PING_URL = "https://timesheet.atgbconnect.com.br/api/ping"
    }

    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)
    private val principal = Handler(Looper.getMainLooper())

    private var callbackDeRede: ConnectivityManager.NetworkCallback? = null

    /** Medição em andamento (para cancelar quando o colaborador escolhe outro caminho). */
    private var medicaoAtual: Medicao? = null

    private class Medicao(val aoConcluir: (EstadoConexao, Long) -> Unit) {
        val entregue = AtomicBoolean(false)
        var limite: Runnable? = null
    }

    /** O aparelho tem alguma rede ativa (Wi-Fi ou dados), mesmo que sem internet de verdade. */
    fun temRedeAtiva(): Boolean = connectivityManager?.activeNetwork != null

    /**
     * Mede a conexão e chama [aoConcluir] na thread principal, uma única vez, com o estado e o tempo gasto.
     * Sem rede ativa o resultado é imediato (SEM_CONEXAO). Com rede, o teste tem limite total de 10 s: o timeout
     * do HttpURLConnection não cobre a resolução de DNS, então o limite é imposto por fora.
     */
    fun medir(aoConcluir: (EstadoConexao, Long) -> Unit) {
        cancelar()

        if (!temRedeAtiva()) {
            aoConcluir(EstadoConexao.SEM_CONEXAO, 0L)
            return
        }

        val medicao = Medicao(aoConcluir)
        medicaoAtual = medicao
        val inicio = System.currentTimeMillis()

        fun entregar(estado: EstadoConexao, tempoMs: Long) {
            if (!medicao.entregue.compareAndSet(false, true)) return
            medicao.limite?.let { principal.removeCallbacks(it) }
            principal.post {
                if (medicaoAtual === medicao) medicaoAtual = null
                medicao.aoConcluir(estado, tempoMs)
            }
        }

        val limite = Runnable { entregar(EstadoConexao.SEM_CONEXAO, ConexaoLogica.LIMITE_FALHA_MS) }
        medicao.limite = limite
        principal.postDelayed(limite, ConexaoLogica.LIMITE_FALHA_MS)

        Thread {
            var respondeu = false
            try {
                val conn = URL(PING_URL).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = ConexaoLogica.LIMITE_FALHA_MS.toInt()
                    conn.readTimeout = ConexaoLogica.LIMITE_FALHA_MS.toInt()
                    conn.useCaches = false
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("Cache-Control", "no-cache")
                    // Qualquer resposta de aplicação (inclusive 404 antes da rota existir) prova que o servidor
                    // foi alcançado. 5xx indica servidor ou proxy fora do ar: não adianta abrir online.
                    respondeu = conn.responseCode in 100..499
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                Log.d(TAG, "Ping sem resposta: ${e.javaClass.simpleName}")
            }
            val tempo = System.currentTimeMillis() - inicio
            entregar(ConexaoLogica.classificar(respondeu, tempo), tempo)
        }.apply { isDaemon = true }.start()
    }

    /** Descarta a medição em andamento (o resultado dela nunca será entregue). */
    fun cancelar() {
        medicaoAtual?.let { medicao ->
            medicao.entregue.set(true)
            medicao.limite?.let { principal.removeCallbacks(it) }
        }
        medicaoAtual = null
    }

    /**
     * Avisa quando a rede do aparelho aparece ou some. É só uma dica para a interface oferecer a reconexão:
     * nunca troca o modo sozinho.
     */
    fun observarRede(aoMudar: (redeDisponivel: Boolean) -> Unit) {
        pararDeObservar()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                principal.post { aoMudar(true) }
            }

            override fun onLost(network: Network) {
                principal.post { aoMudar(temRedeAtiva()) }
            }
        }
        try {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            callbackDeRede = callback
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível observar a rede", e)
        }
    }

    fun pararDeObservar() {
        callbackDeRede?.let {
            try {
                connectivityManager?.unregisterNetworkCallback(it)
            } catch (e: IllegalArgumentException) {
                // já estava desregistrado
            }
        }
        callbackDeRede = null
    }
}
