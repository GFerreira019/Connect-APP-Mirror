package com.atgbconnect.app

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Consulta o endpoint público do timesheet (contrato em docs/API_APP_VERSAO.md do Laravel) no primeiro
 * acesso do dia e avisa quando há versão nova. Qualquer falha (offline, 404, 429, 5xx) é ignorada em
 * silêncio: a checagem nunca pode atrapalhar o uso do app, nem o fluxo offline do timesheet.
 */
class UpdateChecker(
    private val activity: Activity,
    private val installer: ApkInstaller,
    // A MainActivity impede a consulta durante a abertura e no modo offline: nessas situações a conexão está em
    // dúvida e a consulta só competiria com o carregamento da página
    private val podeConsultar: () -> Boolean = { true }
) {

    companion object {
        private const val TAG = "UpdateChecker"
        private const val VERSAO_URL = "https://timesheet.atgbconnect.com.br/api/app/versao"
        private const val PREFS = "update_checker"
        private const val KEY_ULTIMA_CHECAGEM = "ultima_checagem"
        private const val KEY_OBRIGATORIA = "atualizacao_obrigatoria"
        private const val TIMEOUT_MS = 5000
    }

    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Evita checagens e diálogos simultâneos (onResume é chamado a cada volta ao app)
    private var emAndamento = false
    private var dialog: AlertDialog? = null

    private class Versao(
        val disponivel: Boolean,
        val obrigatoria: Boolean,
        val nome: String,
        val notas: String,
        val downloadUrl: String,
        val sha256: String
    )

    private fun hoje(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** Chamar no onResume: consulta no máximo 1 vez por dia, ou a cada abertura se a atualização é obrigatória. */
    fun verificarSeNecessario() {
        if (emAndamento || dialog?.isShowing == true || !podeConsultar()) return
        val jaVerificouHoje = prefs.getString(KEY_ULTIMA_CHECAGEM, null) == hoje()
        if (jaVerificouHoje && !prefs.getBoolean(KEY_OBRIGATORIA, false)) return

        emAndamento = true
        Thread {
            val versao = consultar()
            activity.runOnUiThread {
                emAndamento = false
                if (versao != null && versao.disponivel && !activity.isFinishing && !activity.isDestroyed) {
                    mostrarAviso(versao)
                }
            }
        }.start()
    }

    /** Retorna null em qualquer falha (a checagem é tentada de novo na próxima abertura). */
    private fun consultar(): Versao? {
        return try {
            val url = URL("$VERSAO_URL?version_code=${BuildConfig.VERSION_CODE}")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Accept", "application/json")
            try {
                when (conn.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                        val obrigatoria = json.optBoolean("atualizacao_obrigatoria", false)
                        prefs.edit()
                            .putString(KEY_ULTIMA_CHECAGEM, hoje())
                            .putBoolean(KEY_OBRIGATORIA, obrigatoria)
                            .apply()
                        Versao(
                            disponivel = json.optBoolean("atualizacao_disponivel", false),
                            obrigatoria = obrigatoria,
                            nome = json.optString("version_name"),
                            notas = json.optString("notas").takeIf { it != "null" }.orEmpty(),
                            downloadUrl = json.optString("download_url"),
                            sha256 = json.optString("sha256")
                        )
                    }
                    // Nenhuma versão publicada: nada a avisar, e não precisa consultar de novo hoje
                    HttpURLConnection.HTTP_NOT_FOUND -> {
                        prefs.edit()
                            .putString(KEY_ULTIMA_CHECAGEM, hoje())
                            .putBoolean(KEY_OBRIGATORIA, false)
                            .apply()
                        null
                    }
                    else -> null
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível verificar atualização", e)
            null
        }
    }

    private fun mostrarAviso(versao: Versao) {
        val mensagem = buildString {
            append("A versão ${versao.nome} do ATGB Connect está disponível.")
            if (versao.notas.isNotBlank()) append("\n\n${versao.notas}")
            if (versao.obrigatoria) append("\n\nEsta atualização é obrigatória para continuar usando o app.")
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle("Atualização disponível")
            .setMessage(mensagem)
            .setCancelable(!versao.obrigatoria)
            .setPositiveButton("Atualizar", null)
        if (!versao.obrigatoria) builder.setNegativeButton("Depois", null)

        val novoDialog = builder.create()
        novoDialog.show()
        dialog = novoDialog

        // Listener próprio: no modo obrigatório o diálogo não pode fechar ao tocar em "Atualizar"
        novoDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            baixarAtualizacao(versao)
            if (!versao.obrigatoria) novoDialog.dismiss()
        }
    }

    // O link do download é assinado e vale 1 hora: busca um novo na hora do clique (o do aviso pode ter expirado
    // se o diálogo ficou aberto) e cai para o link já recebido se a nova consulta falhar.
    private fun baixarAtualizacao(versao: Versao) {
        Thread {
            val atual = consultar()
            val url = atual?.downloadUrl?.takeIf { it.isNotBlank() } ?: versao.downloadUrl
            val sha256 = atual?.sha256?.takeIf { it.isNotBlank() } ?: versao.sha256
            // Baixa dentro do app (com conferência do SHA-256); se falhar, o link assinado abre no navegador
            activity.runOnUiThread {
                installer.baixar(url, null, sha256, abrirNoNavegadorSeFalhar = true)
            }
        }.start()
    }
}
