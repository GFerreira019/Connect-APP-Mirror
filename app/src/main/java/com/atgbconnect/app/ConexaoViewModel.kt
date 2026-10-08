package com.atgbconnect.app

import androidx.lifecycle.ViewModel

/**
 * Guarda o modo de operação do app além da vida da Activity (rotação, mudança de tema). Não sobrevive à morte
 * do processo: fechar e abrir o app de novo refaz o teste de conexão, como combinado.
 */
class ConexaoViewModel : ViewModel() {
    val controle = ControleDeModo()

    // A decisão da abertura já foi tomada nesta sessão (evita refazer o teste e a pergunta ao recriar a Activity)
    var aberturaConcluida: Boolean = false
}
