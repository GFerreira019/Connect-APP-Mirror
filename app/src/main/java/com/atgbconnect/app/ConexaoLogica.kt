package com.atgbconnect.app

/** Resultado do teste de conexão com o servidor do timesheet. */
enum class EstadoConexao { ONLINE, LENTA, SEM_CONEXAO }

/** O que o app faz ao abrir, conforme a conexão medida. */
enum class DecisaoAbertura { ABRIR_ONLINE, PERGUNTAR, ABRIR_OFFLINE }

/** O que o app faz quando o colaborador toca em "Tentar conectar" no modo offline. */
enum class DecisaoReconexao { VOLTAR_ONLINE, PERGUNTAR, CONTINUAR_OFFLINE }

/**
 * Regras de decisão da conexão, sem nada do Android (testáveis em JUnit puro).
 *
 * Os limiares consideram as obras com pouco sinal: uma rede lenta mas utilizável NÃO é empurrada para o
 * offline sozinha. Ela cai em LENTA e o colaborador escolhe entre aguardar e usar o modo offline.
 */
object ConexaoLogica {

    // Resposta do ping em até 3 s = rápida o bastante para abrir o ERP normalmente
    const val LIMITE_RAPIDA_MS = 3_000L

    // Sem resposta em 10 s (ou erro) = sem conexão com o servidor
    const val LIMITE_FALHA_MS = 10_000L

    /**
     * @param respondeu o servidor devolveu alguma resposta HTTP (o conteúdo não importa: basta ele ter respondido)
     * @param tempoMs tempo até a resposta chegar
     */
    fun classificar(respondeu: Boolean, tempoMs: Long): EstadoConexao = when {
        !respondeu -> EstadoConexao.SEM_CONEXAO
        tempoMs > LIMITE_FALHA_MS -> EstadoConexao.SEM_CONEXAO
        tempoMs > LIMITE_RAPIDA_MS -> EstadoConexao.LENTA
        else -> EstadoConexao.ONLINE
    }

    fun decidirAbertura(estado: EstadoConexao): DecisaoAbertura = when (estado) {
        EstadoConexao.ONLINE -> DecisaoAbertura.ABRIR_ONLINE
        EstadoConexao.LENTA -> DecisaoAbertura.PERGUNTAR
        EstadoConexao.SEM_CONEXAO -> DecisaoAbertura.ABRIR_OFFLINE
    }

    fun decidirReconexao(estado: EstadoConexao): DecisaoReconexao = when (estado) {
        EstadoConexao.ONLINE -> DecisaoReconexao.VOLTAR_ONLINE
        EstadoConexao.LENTA -> DecisaoReconexao.PERGUNTAR
        EstadoConexao.SEM_CONEXAO -> DecisaoReconexao.CONTINUAR_OFFLINE
    }
}

/**
 * Modo de operação do app. O modo offline forçado vale até fechar e abrir o app (a instância vive no
 * ViewModel, que sobrevive à recriação da Activity, mas não à morte do processo).
 */
class ControleDeModo {

    var offlineForcado: Boolean = false
        private set

    // Última medição conhecida (para a interface window.AndroidConexao.estado())
    var ultimoEstado: EstadoConexao? = null
        private set

    fun registrarMedicao(estado: EstadoConexao) {
        ultimoEstado = estado
    }

    /** Abertura do app: aplica a decisão e, se for o caso, já entra no modo offline. */
    fun aoAbrir(estado: EstadoConexao): DecisaoAbertura {
        registrarMedicao(estado)
        val decisao = ConexaoLogica.decidirAbertura(estado)
        if (decisao == DecisaoAbertura.ABRIR_OFFLINE) offlineForcado = true
        return decisao
    }

    /** O colaborador escolheu "Usar modo offline" (pergunta da abertura, vigia de carregamento ou tela de erro). */
    fun escolherOffline() {
        offlineForcado = true
    }

    /** O colaborador escolheu aguardar a conexão online. */
    fun escolherAguardarOnline() {
        offlineForcado = false
    }

    /**
     * "Tentar conectar" no modo offline. Só sai do modo offline quando a conexão está boa (VOLTAR_ONLINE);
     * com conexão lenta quem decide é o colaborador (PERGUNTAR), e sem conexão o modo continua.
     */
    fun aoTentarConectar(estado: EstadoConexao): DecisaoReconexao {
        registrarMedicao(estado)
        val decisao = ConexaoLogica.decidirReconexao(estado)
        if (decisao == DecisaoReconexao.VOLTAR_ONLINE) offlineForcado = false
        return decisao
    }

    /** Texto de window.AndroidConexao.estado(). */
    fun estadoParaSite(): String = when {
        offlineForcado -> "offline-forcado"
        ultimoEstado == EstadoConexao.LENTA -> "lenta"
        else -> "online"
    }
}
