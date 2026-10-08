package com.atgbconnect.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regras de decisão da conexão (sem Android). Os limiares são os das obras com pouco sinal:
 * rápida até 3 s, lenta de 3 s a 10 s, sem conexão acima disso ou sem resposta.
 */
class ConexaoLogicaTest {

    // ── Classificação do teste de conexão ──────────────────────────────────────────────────────────────

    @Test
    fun resposta_rapida_e_online() {
        assertEquals(EstadoConexao.ONLINE, ConexaoLogica.classificar(true, 120))
        assertEquals(EstadoConexao.ONLINE, ConexaoLogica.classificar(true, 0))
    }

    @Test
    fun exatamente_no_limite_de_3_segundos_ainda_e_online() {
        assertEquals(EstadoConexao.ONLINE, ConexaoLogica.classificar(true, 3_000))
    }

    @Test
    fun entre_3_e_10_segundos_e_lenta() {
        assertEquals(EstadoConexao.LENTA, ConexaoLogica.classificar(true, 3_001))
        assertEquals(EstadoConexao.LENTA, ConexaoLogica.classificar(true, 7_500))
        assertEquals(EstadoConexao.LENTA, ConexaoLogica.classificar(true, 10_000))
    }

    @Test
    fun acima_de_10_segundos_e_sem_conexao() {
        assertEquals(EstadoConexao.SEM_CONEXAO, ConexaoLogica.classificar(true, 10_001))
    }

    @Test
    fun erro_ou_timeout_sem_resposta_e_sem_conexao_qualquer_que_seja_o_tempo() {
        assertEquals(EstadoConexao.SEM_CONEXAO, ConexaoLogica.classificar(false, 50))
        assertEquals(EstadoConexao.SEM_CONEXAO, ConexaoLogica.classificar(false, 4_000))
        assertEquals(EstadoConexao.SEM_CONEXAO, ConexaoLogica.classificar(false, 10_000))
    }

    @Test
    fun rede_ausente_chega_como_sem_resposta() {
        // Sem rede ativa o monitor entrega SEM_CONEXAO direto (respondeu=false, tempo 0)
        assertEquals(EstadoConexao.SEM_CONEXAO, ConexaoLogica.classificar(false, 0))
    }

    // ── Decisões ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun decisao_da_abertura() {
        assertEquals(DecisaoAbertura.ABRIR_ONLINE, ConexaoLogica.decidirAbertura(EstadoConexao.ONLINE))
        assertEquals(DecisaoAbertura.PERGUNTAR, ConexaoLogica.decidirAbertura(EstadoConexao.LENTA))
        assertEquals(DecisaoAbertura.ABRIR_OFFLINE, ConexaoLogica.decidirAbertura(EstadoConexao.SEM_CONEXAO))
    }

    @Test
    fun decisao_da_reconexao() {
        assertEquals(DecisaoReconexao.VOLTAR_ONLINE, ConexaoLogica.decidirReconexao(EstadoConexao.ONLINE))
        assertEquals(DecisaoReconexao.PERGUNTAR, ConexaoLogica.decidirReconexao(EstadoConexao.LENTA))
        assertEquals(DecisaoReconexao.CONTINUAR_OFFLINE, ConexaoLogica.decidirReconexao(EstadoConexao.SEM_CONEXAO))
    }

    // ── Máquina de estados do modo ─────────────────────────────────────────────────────────────────────

    @Test
    fun abertura_online_nao_forca_offline() {
        val controle = ControleDeModo()
        assertEquals(DecisaoAbertura.ABRIR_ONLINE, controle.aoAbrir(EstadoConexao.ONLINE))
        assertFalse(controle.offlineForcado)
        assertEquals("online", controle.estadoParaSite())
    }

    @Test
    fun abertura_sem_conexao_entra_no_modo_offline_automaticamente() {
        val controle = ControleDeModo()
        assertEquals(DecisaoAbertura.ABRIR_OFFLINE, controle.aoAbrir(EstadoConexao.SEM_CONEXAO))
        assertTrue(controle.offlineForcado)
        assertEquals("offline-forcado", controle.estadoParaSite())
    }

    @Test
    fun abertura_lenta_pergunta_e_aguardar_online_mantem_o_modo_online() {
        val controle = ControleDeModo()
        assertEquals(DecisaoAbertura.PERGUNTAR, controle.aoAbrir(EstadoConexao.LENTA))
        // Enquanto o colaborador não escolhe, nada é forçado; o site vê a conexão como lenta
        assertFalse(controle.offlineForcado)
        assertEquals("lenta", controle.estadoParaSite())

        controle.escolherAguardarOnline()
        assertFalse(controle.offlineForcado)
    }

    @Test
    fun abertura_lenta_e_escolher_offline_forca_o_modo_offline() {
        val controle = ControleDeModo()
        controle.aoAbrir(EstadoConexao.LENTA)
        controle.escolherOffline()
        assertTrue(controle.offlineForcado)
        // O modo forçado prevalece sobre a medição para o que o site enxerga
        assertEquals("offline-forcado", controle.estadoParaSite())
    }

    @Test
    fun reconexao_bem_sucedida_sai_do_modo_offline() {
        val controle = ControleDeModo()
        controle.aoAbrir(EstadoConexao.SEM_CONEXAO)
        assertTrue(controle.offlineForcado)

        assertEquals(DecisaoReconexao.VOLTAR_ONLINE, controle.aoTentarConectar(EstadoConexao.ONLINE))
        assertFalse(controle.offlineForcado)
        assertEquals("online", controle.estadoParaSite())
    }

    @Test
    fun reconexao_sem_conexao_mantem_o_modo_offline() {
        val controle = ControleDeModo()
        controle.escolherOffline()

        assertEquals(DecisaoReconexao.CONTINUAR_OFFLINE, controle.aoTentarConectar(EstadoConexao.SEM_CONEXAO))
        assertTrue(controle.offlineForcado)
    }

    @Test
    fun reconexao_lenta_pergunta_e_so_sai_do_modo_se_o_colaborador_aceitar() {
        val controle = ControleDeModo()
        controle.escolherOffline()

        // Conexão lenta: o modo continua até o colaborador decidir
        assertEquals(DecisaoReconexao.PERGUNTAR, controle.aoTentarConectar(EstadoConexao.LENTA))
        assertTrue(controle.offlineForcado)

        // Escolheu continuar offline: nada muda
        assertTrue(controle.offlineForcado)

        // Escolheu aguardar online
        controle.escolherAguardarOnline()
        assertFalse(controle.offlineForcado)
    }

    @Test
    fun estado_medido_so_aparece_para_o_site_quando_nao_ha_modo_forcado() {
        val controle = ControleDeModo()
        assertNull(controle.ultimoEstado)
        assertEquals("online", controle.estadoParaSite())

        controle.registrarMedicao(EstadoConexao.LENTA)
        assertEquals("lenta", controle.estadoParaSite())

        controle.registrarMedicao(EstadoConexao.ONLINE)
        assertEquals("online", controle.estadoParaSite())
    }

    @Test
    fun varias_tentativas_de_reconexao_seguidas_terminam_online_quando_a_rede_volta() {
        val controle = ControleDeModo()
        controle.aoAbrir(EstadoConexao.SEM_CONEXAO)

        assertEquals(DecisaoReconexao.CONTINUAR_OFFLINE, controle.aoTentarConectar(EstadoConexao.SEM_CONEXAO))
        assertEquals(DecisaoReconexao.CONTINUAR_OFFLINE, controle.aoTentarConectar(EstadoConexao.SEM_CONEXAO))
        assertEquals(DecisaoReconexao.VOLTAR_ONLINE, controle.aoTentarConectar(EstadoConexao.ONLINE))
        assertFalse(controle.offlineForcado)
    }
}
