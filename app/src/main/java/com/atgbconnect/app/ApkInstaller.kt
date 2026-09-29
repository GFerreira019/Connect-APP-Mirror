package com.atgbconnect.app

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import java.io.File
import java.security.MessageDigest

/**
 * Baixa o APK de atualização com o DownloadManager, mostra uma barra de progresso no app e, ao terminar,
 * pergunta se o usuário quer instalar. O download reaproveita o cookie de sessão do WebView, então os botões
 * da página /app funcionam sem link assinado; o link assinado do aviso de atualização também funciona.
 *
 * O Android sempre pede confirmação para instalar: instalação silenciosa só existe para apps de sistema.
 */
class ApkInstaller(private val activity: AppCompatActivity) {

    companion object {
        private const val TAG = "ApkInstaller"
        const val APK_MIME = "application/vnd.android.package-archive"
        private const val NOME_ARQUIVO = "atgb-connect-update.apk"
        private const val INTERVALO_PROGRESSO_MS = 500L
        private const val BYTES_POR_MB = 1024.0 * 1024.0
    }

    private class Pedido(
        val url: String,
        val userAgent: String?,
        val sha256: String?,
        val abrirNoNavegadorSeFalhar: Boolean
    )

    private val downloadManager = activity.getSystemService(DownloadManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    // Download em andamento (o receiver ignora conclusões de outros downloads do sistema)
    private var downloadId = -1L
    private var pedidoAtual: Pedido? = null

    // Pedido que aguarda o usuário liberar "Instalar apps desconhecidos" para este app
    private var pedidoPendente: Pedido? = null

    // APK já baixado e conferido, esperando o usuário voltar ao app para confirmar a instalação
    private var arquivoPronto: File? = null

    private var dialogProgresso: AlertDialog? = null
    private var barra: ProgressBar? = null
    private var textoProgresso: TextView? = null
    private var dialogInstalar: AlertDialog? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            if (id != -1L && id == downloadId) concluir(id)
        }
    }

    // O receiver pode perder o aviso de conclusão (ex.: app em segundo plano); o polling também detecta o fim
    private val atualizarProgresso = object : Runnable {
        override fun run() {
            val id = downloadId
            if (id == -1L) return
            consultarProgresso(id)
            handler.postDelayed(this, INTERVALO_PROGRESSO_MS)
        }
    }

    fun registrar() {
        ContextCompat.registerReceiver(
            activity, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun liberar() {
        handler.removeCallbacks(atualizarProgresso)
        dialogProgresso?.dismiss()
        dialogInstalar?.dismiss()
        try {
            activity.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            // não estava registrado
        }
    }

    /**
     * Inicia o download. [sha256] (opcional) confere a integridade antes de oferecer a instalação.
     * [abrirNoNavegadorSeFalhar] só deve ser true com link assinado, que funciona fora do WebView (sem sessão).
     */
    fun baixar(url: String, userAgent: String?, sha256: String? = null, abrirNoNavegadorSeFalhar: Boolean = false) {
        if (downloadId != -1L) {
            Toast.makeText(activity, "Já existe um download em andamento.", Toast.LENGTH_SHORT).show()
            return
        }
        val pedido = Pedido(url, userAgent, sha256, abrirNoNavegadorSeFalhar)

        if (!activity.packageManager.canRequestPackageInstalls()) {
            pedidoPendente = pedido
            pedirPermissaoDeInstalacao()
            return
        }
        iniciar(pedido)
    }

    /**
     * Chamar no onResume: retoma o download se o usuário acabou de liberar a instalação nas configurações
     * e oferece a instalação de um APK que terminou de baixar enquanto o app estava em segundo plano.
     */
    fun aoRetomar() {
        val pedido = pedidoPendente
        if (pedido != null && activity.packageManager.canRequestPackageInstalls()) {
            pedidoPendente = null
            iniciar(pedido)
        }

        arquivoPronto?.let {
            arquivoPronto = null
            perguntarInstalacao(it)
        }
    }

    private fun pedirPermissaoDeInstalacao() {
        AlertDialog.Builder(activity)
            .setTitle("Permitir instalação")
            .setMessage("Para instalar a atualização, é preciso permitir que o ATGB Connect instale aplicativos. Na próxima tela, ative a opção e volte ao app: o download começa automaticamente.")
            .setPositiveButton("Abrir configurações") { _, _ ->
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                )
            }
            .setNegativeButton("Cancelar") { _, _ -> pedidoPendente = null }
            .setOnCancelListener { pedidoPendente = null }
            .show()
    }

    private fun iniciar(pedido: Pedido) {
        val pasta = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        if (pasta == null) {
            falhar(pedido, "Armazenamento indisponível.")
            return
        }

        try {
            val arquivo = File(pasta, NOME_ARQUIVO)
            if (arquivo.exists()) arquivo.delete()

            val request = DownloadManager.Request(Uri.parse(pedido.url))
                .setTitle("ATGB Connect")
                .setDescription("Baixando atualização")
                .setMimeType(APK_MIME)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(arquivo))

            CookieManager.getInstance().getCookie(pedido.url)?.let { request.addRequestHeader("Cookie", it) }
            pedido.userAgent?.let { request.addRequestHeader("User-Agent", it) }

            pedidoAtual = pedido
            downloadId = downloadManager.enqueue(request)
            mostrarProgresso()
            handler.postDelayed(atualizarProgresso, INTERVALO_PROGRESSO_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível iniciar o download", e)
            falhar(pedido, "Não foi possível iniciar o download.")
        }
    }

    // ── Barra de progresso ──

    private fun mostrarProgresso() {
        val margem = (20 * activity.resources.displayMetrics.density).toInt()

        val texto = TextView(activity).apply { text = "Iniciando download…" }
        val progresso = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
        }
        val conteudo = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margem, margem / 2, margem, 0)
            addView(texto)
            addView(
                progresso,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        textoProgresso = texto
        barra = progresso
        dialogProgresso = AlertDialog.Builder(activity)
            .setTitle("Baixando atualização")
            .setView(conteudo)
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> cancelar() }
            .show()
    }

    private fun fecharProgresso() {
        dialogProgresso?.dismiss()
        dialogProgresso = null
        barra = null
        textoProgresso = null
    }

    private fun cancelar() {
        val id = downloadId
        downloadId = -1L
        handler.removeCallbacks(atualizarProgresso)
        if (id != -1L) downloadManager.remove(id)
        fecharProgresso()
    }

    private fun consultarProgresso(id: Long) {
        downloadManager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (!cursor.moveToFirst()) return
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                concluir(id)
                return
            }

            val baixado = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))

            // Sem Content-Length o total vem como -1: a barra fica indeterminada
            if (total > 0) {
                val percentual = (baixado * 100 / total).toInt()
                barra?.isIndeterminate = false
                barra?.progress = percentual
                textoProgresso?.text = "%d%% · %.1f de %.1f MB".format(percentual, baixado / BYTES_POR_MB, total / BYTES_POR_MB)
            } else {
                barra?.isIndeterminate = true
                textoProgresso?.text = "%.1f MB baixados".format(baixado / BYTES_POR_MB)
            }
        }
    }

    // ── Conclusão e instalação ──

    private fun concluir(id: Long) {
        // Chamado pelo receiver e pelo polling: só o primeiro que chegar processa
        if (id != downloadId) return
        val pedido = pedidoAtual ?: return
        downloadId = -1L
        handler.removeCallbacks(atualizarProgresso)

        val sucesso = downloadManager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            cursor.moveToFirst() &&
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        }
        val arquivo = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, NOME_ARQUIVO) }

        if (!sucesso || arquivo == null || !arquivo.exists()) {
            falhar(pedido, "Falha ao baixar a atualização.")
            return
        }

        textoProgresso?.text = "Verificando arquivo…"
        barra?.isIndeterminate = true

        // Hash de ~13 MB é rápido, mas fica fora da thread principal por segurança
        Thread {
            val integro = pedido.sha256.isNullOrBlank() || calcularSha256(arquivo).equals(pedido.sha256, ignoreCase = true)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                fecharProgresso()
                if (integro) {
                    // Em segundo plano o Android bloqueia abrir telas sozinho: fica pendente até o app voltar
                    if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        perguntarInstalacao(arquivo)
                    } else {
                        arquivoPronto = arquivo
                    }
                } else {
                    arquivo.delete()
                    falhar(pedido, "O arquivo baixado está corrompido. Tente novamente.")
                }
            }
        }.start()
    }

    private fun perguntarInstalacao(arquivo: File) {
        dialogInstalar = AlertDialog.Builder(activity)
            .setTitle("Download concluído")
            .setMessage("A atualização foi baixada. Deseja instalar agora?")
            .setPositiveButton("Instalar") { _, _ -> abrirInstalador(arquivo) }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun abrirInstalador(arquivo: File) {
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", arquivo)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível abrir o instalador", e)
            Toast.makeText(activity, "Não foi possível abrir o instalador.", Toast.LENGTH_LONG).show()
        }
    }

    // Plano B: com link assinado, o navegador do celular consegue baixar sem sessão
    private fun falhar(pedido: Pedido, mensagem: String) {
        fecharProgresso()
        Toast.makeText(activity, mensagem, Toast.LENGTH_LONG).show()
        if (pedido.abrirNoNavegadorSeFalhar) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pedido.url)))
            } catch (e: Exception) {
                Log.w(TAG, "Não foi possível abrir o navegador", e)
            }
        }
    }

    private fun calcularSha256(arquivo: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        arquivo.inputStream().use { entrada ->
            val buffer = ByteArray(8192)
            while (true) {
                val lidos = entrada.read(buffer)
                if (lidos < 0) break
                digest.update(buffer, 0, lidos)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
