# Conexão instável e modo offline do app

Resolve a tela branca ao abrir o app com sinal fraco (Wi-Fi ou 3G conectado, mas rede muito lenta ou quase sem
conexão). Versão do app: 1.09 (versionCode 10).

## Por que a tela ficava branca

1. `isOnline()` só olhava `NET_CAPABILITY_INTERNET`, que é verdadeira com sinal fraco; o app carregava o ERP e o
   WebView esperava sem limite, com fundo branco.
2. O desvio para o modo offline só acontecia em `onReceivedError`, que em rede lenta demora ou nunca ocorre.
3. Não havia tela de carregamento nem controle da espera.

## Como funciona agora

### 1. Teste de conexão real (`ConnectionMonitor`)
- `GET https://timesheet.atgbconnect.com.br/api/ping` (204, sem login e sem sessão), com limite total de 10 s imposto
  por fora (o timeout do `HttpURLConnection` não cobre DNS).
- Qualquer resposta HTTP de 100 a 499 prova que o servidor foi alcançado (um 404 antes da rota existir também vale).
  5xx = servidor ou proxy fora do ar = sem conexão.
- Sem rede ativa o resultado é imediato (sem conexão).
- `NET_CAPABILITY_VALIDATED` não é usada como veredito: redes corporativas que bloqueiam a checagem do Google ainda
  podem alcançar o nosso servidor.

Limiares (constantes em `ConexaoLogica`, fáceis de ajustar depois de testar em campo):

| Resposta do ping | Estado |
|---|---|
| até 3 s | ONLINE |
| de 3 s a 10 s | LENTA |
| erro, sem resposta ou mais de 10 s | SEM_CONEXAO |

### 2. Abertura do app
Tela de carregamento do app (marca, barra e texto), nunca o fundo branco. Depois de 3 s sem resposta aparece
"Conexão lenta, aguardando…" e o botão **Usar modo offline**.

| Estado medido | O que o app faz |
|---|---|
| ONLINE | abre o ERP como antes |
| LENTA | pergunta: **Aguardar online** ou **Usar modo offline** (destacado) |
| SEM_CONEXAO | abre direto no modo offline, com o aviso "Sem conexão: modo offline" |

### 3. Modo offline forçado
Vale até fechar e abrir o app. O app não desliga a internet do aparelho; simula só para o WebView:
- `WebView.setNetworkAvailable(false)`: `navigator.onLine` fica falso e o site se comporta como no modo avião;
- cache do WebView em `LOAD_CACHE_ELSE_NETWORK`;
- mensagem `{tipo:'modo-offline', ativo:true}` ao service worker (o site também envia sozinho, a partir de
  `navigator.onLine`);
- páginas que não são do timesheet (ERP etc.) mostram "O ERP precisa de internet" em vez de ficar penduradas;
- sem nenhum cookie do timesheet (nunca houve login neste aparelho) ou sem a página guardada: "O primeiro acesso
  precisa de internet", com **Tentar conectar**.

Faixa fina e fixa no topo, com o botão **Tentar conectar** (preenchido, igual nos dois estados) e o ícone de "sem rede"
colado ao fim do texto:
- **Conexão Offline - Rede Indisponível**: o aparelho não tem nenhuma rede ativa;
- **Conexão Offline - Rede Instável**: há rede (Wi-Fi ou dados), mas o servidor não respondeu direito.
O texto acompanha a rede do aparelho em tempo real, e o modo nunca muda sozinho. **Tentar conectar** refaz o teste:
- ONLINE: sai do modo offline e recarrega a página online;
- LENTA: pergunta de novo (**Aguardar online** / **Continuar offline**);
- SEM_CONEXAO: "Ainda sem conexão com o servidor" e o modo continua.

### 4. Vigia de carregamento (modo online)
Se uma página ficar 15 s sem NENHUM avanço de carregamento, aparece "Carregando devagar…" com **Aguardar mais**
(renova o vigia por 30 s) e **Usar modo offline**. Erro de carregamento da página mostra **Tentar de novo** e
**Usar modo offline**. O antigo desvio automático para o offline foi removido: quem decide é o colaborador.

### 5. Interface para o site: `window.AndroidConexao`
- `estado()` retorna `'online'`, `'lenta'` ou `'offline-forcado'`;
- `tentarConectar()` (só tem efeito no modo offline).
O site usa a existência dessa interface para NÃO mostrar a própria faixa de conexão dentro do app.

### 6. Outras mudanças
- Fundo escuro (`#0F172A`, mesma base do sistema) na janela e no WebView: sem flash branco.
- `configChanges` na Activity: girar a tela não recarrega a página nem perde o estado; o modo escolhido fica em um
  `ViewModel` (sobrevive a recriação, mas não a fechar o app).
- A consulta de atualização (`UpdateChecker`) não roda durante a abertura nem no modo offline.
- Detalhe do Chromium: depois de `setNetworkAvailable`, o WebView deixa de acompanhar a rede sozinho. Por isso o app
  repassa as mudanças de rede (`NetworkCallback`) ao WebView fora do modo offline forçado.

## Dependências no site (Laravel)
- `GET /api/ping` (204, sem sessão, fora do cache do service worker) — PR `feat/conexao-instavel-web`.
- Service worker que aceita `{tipo:'modo-offline', ativo}` e a faixa de conexão que se esconde quando existe
  `window.AndroidConexao`.
Se a rota ainda não estiver publicada, o app funciona: o 404 conta como "servidor alcançado" (só não distingue um
servidor sem a rota de um servidor saudável).

## Testes automatizados
`./gradlew testDebugUnitTest` — `ConexaoLogicaTest` (17 casos): classificação nos limites de 3 s e 10 s, erro e
timeout, rede ausente, decisões de abertura e de reconexão, e a máquina de estados do modo (online, lenta com as duas
escolhas, offline automático, forçado, reconexão com sucesso, com falha e repetida).

## Roteiro manual no aparelho
Só um aparelho real valida o que depende do Android e do WebView. Antes: abrir o sistema com internet boa pelo menos
uma vez e fazer login (para o service worker guardar as telas e existirem os cookies).

1. **Rede boa:** abrir o app. Deve aparecer a tela de carregamento do app por instantes e o ERP abrir normalmente.
2. **Wi-Fi sem internet de verdade** (roteador sem saída, ou hotspot de outro celular com os dados desligados):
   abrir o app. Em até ~10 s deve abrir sozinho no modo offline, com o aviso e a faixa. Sem tela branca.
3. **Rede lenta** (hotspot com dados muito limitados, ou um celular em área de sinal ruim): abrir o app. Aos 3 s deve
   aparecer "Conexão lenta, aguardando…" com **Usar modo offline**. Se a resposta chegar entre 3 s e 10 s, deve
   aparecer a pergunta **Aguardar online / Usar modo offline**. Testar as duas escolhas.
4. **Modo avião:** abrir o app: modo offline direto. Fazer uma entrada e uma saída offline (a fila deve funcionar).
5. **Reconexão:** no modo offline, religar a rede e tocar em **Tentar conectar**: deve voltar ao online e a fila
   sincronizar. Repetir com a rede ainda ruim: deve manter o modo e avisar.
6. **Rede piorando no meio do uso:** com o app online, degradar a rede e abrir uma página nova. Após ~15 s sem avanço
   deve aparecer "Carregando devagar…". Testar **Aguardar mais** e **Usar modo offline**.
7. **ERP no modo offline:** tentar abrir um link para o ERP: deve mostrar "O ERP precisa de internet".
8. **Primeiro acesso:** limpar os dados do app (ou instalar num aparelho novo) sem internet: deve mostrar "O primeiro
   acesso precisa de internet".
9. **Rotação e botão voltar:** girar a tela durante a abertura e no modo offline (nada deve recarregar nem perder o
   modo); voltar fecha avisos antes de navegar.
10. **Google Maps e atualização do app:** conferir que o link do mapa ainda abre fora do app e que o aviso de
    atualização continua funcionando com internet boa.

## O que só o aparelho consegue validar
- Se `LOAD_CACHE_ELSE_NETWORK` combina bem com o service worker (alternativa: `LOAD_CACHE_ONLY` para falhar rápido).
- O comportamento do WebView após `setNetworkAvailable` em cada versão do Android/WebView.
- A faixa do modo offline em aparelhos com entalhe (`displayCutout`).
- Os limiares de 3 s e 10 s com o sinal real das obras.
