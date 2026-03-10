# DepChain – Etapa 1 (Sistemas de Elevada Confiabilidade)

## How to run

```sh
./scripts/generate_all.sh
mvn clean install
```

### How to run server

```
mvn compile exec:java -Dexec.args="server 0 --debug"
```

### How to run client

```
mvn compile exec:java -Dexec.args="client"
```

Este repositório contém o projeto DepChain (Stage 1), alinhado com o enunciado em `project_details.md`. A estrutura está organizada em camadas (config, rede, consenso, falhas, criptografia, blockchain, cliente) e parte da pilha de rede e dos esqueletos de consenso e serviço já estão no lugar.

---

## Alinhamento com o enunciado

A estrutura do projeto está **alinhada** com o `project_details.md`:

- **Membros estáticos**: configuração de membros e endereços em `config` (`SystemConfig`, `NodeInfo`).
- **Rede em UDP**: comunicação base em UDP (`network/udp`), sem TLS; em cima estão as abstrações de ligação.
- **Abstrações em camadas**: Fair Loss → Stubborn → Authenticated Perfect Link (L02: FLL, SL, APL sobre SL).
- **Consenso Basic HotStuff**: pacote `consensus/hotstuff` com `HotStuffNode` (Init, Propose, onDecide), mais estruturas de apoio (Block, Proposal, Vote, QuorumCertificate, LeaderElection).
- **Serviço de blockchain**: interface `BlockchainService` e implementação em memória com lista append-only (`InMemoryBlockchainService`).
- **Cliente**: interface `ClientLibrary` com `<append, string>` e aplicação de exemplo `ClientApp`.
- **Testes**: JUnit para camadas e componentes; lugar reservado para simulador de rede e comportamento bizantino (`simulator`).

---

## O que já está feito

- **Step 2 – Authenticated Perfect Links**  
  - Implementação de **Fair Loss Link** sobre UDP (`BasicFairLossLink`, `UdpEndpoint`).  
  - **Stubborn Link** (`BasicStubbornLink`) com reenvios configuráveis.  
  - **Authenticated Perfect Link** (`BasicAuthenticatedPerfectLink`) com numeração de sequência, supressão de duplicados e assinaturas via `CryptoProvider`.

- **Configuração**  
  - `SystemConfig`: membros estáticos, `n`, `f`, nó local, chave privada local.  
  - `NodeInfo`: id e endereço de rede por nó.

- **Step 3 – Consenso Basic HotStuff (sem falhas)**  
  - `HotStuffNode`: Init, Propose, Decide (upcall); três fases prepare/pre-commit/commit; quórum 2f+1 (L03/L04); rotação de líder por view (L02: rank = view mod N); forwarding do QC da view anterior na proposta (project_details).  
  - Tipos: `Block`, `Proposal`, `Vote`, `QuorumCertificate`, `LeaderElection`, `ConsensusWire`.

- **Blockchain**  
  - `BlockchainService` e `InMemoryBlockchainService` com `append()`, `onDecide()` e `getAll()`; `onDecide()` já adiciona ao log.

- **Step 4 – Deteção de falhas (crash)**  
  - `FailureDetector` com `isSuspected`, `getSuspected`, `addListener` (L02: indicação &lt;crash, p&gt;).  
  - `SimpleTimeoutFailureDetector`: heartbeats periódicos + timeout → suspeitar nó (project_details: "simple timeout-based failure detector is sufficient").  
  - `AplMultiplexer`: primeiro byte no wire 0=consenso, 1=heartbeat; permite enviar heartbeats sem misturar com consenso.  
  - Integração: quando o líder é suspeito, `HotStuffNode.advanceView()` avança para a view seguinte (novo líder).

- **Step 5 – Processos bizantinos**  
  - **Propostas:** o líder assina `block.toBytes()`; réplicas verificam com a chave pública do líder antes de aceitar.  
  - **Votos:** cada réplica assina o voto; o líder verifica a assinatura e só conta votos válidos.  
  - **QC:** o certificado inclui o mapa (voterId → assinatura); quem recebe um QC verifica que há pelo menos 2f+1 assinaturas válidas (impede líder bizantino de forjar QC).  
  - `CryptoProvider` (Java Crypto) usado na APL e no consenso; `JavaCryptoProvider` (RSA) já integrado.

- **Servidor e cliente (esqueleto)**  
  - `NodeServer` faz a ponte entre `HotStuffNode` e `BlockchainService`; `ClientApp` é um placeholder que deve usar `ClientLibrary`.

- **Testes**  
  - `BasicFairLossLinkTest`, `InMemoryBlockchainServiceTest`, `HotStuffConsensusTest` (4 nós, uma e duas decisões).

---

## Alinhamento com as aulas (L01–L04)

- **L02 – Abstrações:** Fair Loss (FLL1–FLL3), Stubborn (SL1–SL2), Perfect Links (PL1–PL3), Authenticated Perfect Links (APL1–APL3); líder por round = rank r mod N; falhas crash vs. bizantinas.
- **L03/L04 – Quórum bizantino:** segurança exige intersecção de dois quóruns em ≥1 processo correcto; Q = 2f+1, N > 3f; usado no consenso para contar votos.
- **project_details:** Basic HotStuff (Algorithm 2), sem chaining; rotação de líder baseada em forwarding de QC; Init, Propose, Decide; upcall no Decide; cliente &lt;append, string&gt;; UDP e camadas em cima.

---

## O que falta fazer (próximos passos)

1. ~~**Step 3 – HotStuff sem tolerância a faltas**~~ **Feito.**  
   - HotStuff Algorithm 2 com três fases, quórum 2f+1, líder view mod N, high QC na proposta.

2. ~~**Step 4 – Deteção de falhas (crash)**~~ **Feito.**  
   - `SimpleTimeoutFailureDetector` (heartbeats + timeout); quando líder é suspeito, avançar view.

3. ~~**Step 5 – Processos bizantinos**~~ **Feito.**  
   - Propostas e votos assinados; QC com assinaturas verificáveis; líder bizantino não consegue forjar QC.

4. **Step 6 – Biblioteca de cliente e fluxo completo**  
   - Implementar uma classe que implemente `ClientLibrary` e comunique com os membros da blockchain (ex.: enviar pedidos de append e esperar confirmação).  
   - Ligar `InMemoryBlockchainService.append()` ao primitive `Propose` do consenso (preencher o “gap” cliente ↔ BFT).  
   - Completar `ClientApp` (parsing de argumentos e chamadas a `ClientLibrary.append()`).

5. **Testes intrusivos e demos**  
   - Completar `NetworkSimulator` (atrasos, perdas, duplicados, reordenação).  
   - Completar `ByzantineBehavior` para inyectar falhas em testes.  
   - Adicionar testes que usem o simulador e nós bizantinos.  
   - Preparar demos que mostrem deteção de comportamento bizantino (para a submissão).

6. **Entrega**  
   - README com instruções para correr demos/testes.  
   - Relatório (até 5 páginas, formato LNCS) com justificação do desenho, ameaças e mecanismos de protecção.

---

## Guidance para Step 6 – Cliente (biblioteca e fluxo completo)

Texto para quem for implementar a parte do cliente. O enunciado pede um cliente que submete pedidos &lt;append, string&gt; e espera uma resposta a confirmar se e quando o pedido foi executado.

### 1. Implementação da `ClientLibrary`

A interface já existe em `client/ClientLibrary.java`: `CompletableFuture<Void> append(String value)`. Falta **uma classe que a implemente** e que:

- **Comunique com os membros da blockchain**  
  O cliente corre noutra máquina/processo, por isso tem de enviar pedidos pela rede para os nós. Isso implica:
  - conhecer os endereços de (alguns) membros — via config ou argumentos (ex.: lista de host:port);
  - abrir ligação (ex.: UDP, reutilizando `UdpEndpoint` ou uma camada simples) para esses nós;
  - serializar o pedido “append &lt;string&gt;” e enviá-lo.

- **Preencha o “gap” cliente ↔ BFT**  
  O enunciado deixa como decisão de desenho como é que um pedido de cliente vira uma proposta BFT. Opções típicas:
  - **Enviar a um único nó (ex.: líder ou um “proxy”):** esse nó recebe o pedido e chama `blockchainService.append(value)` (que já está ligado a `hotStuffNode.propose(value)`). O cliente espera uma resposta desse nó.
  - **Enviar a todos os nós (ou a um quórum):** qualquer nó que receba pode fazer o propose; o cliente espera uma resposta de “decidido” (ex.: de um nó, ou após f+1 respostas).

- **Resposta ao cliente**  
  O enunciado pede que o cliente **espere uma resposta que confirme se e quando o pedido foi executado**. Por isso a implementação deve:
  - fazer o append de forma assíncrona (como na interface);
  - **completar o `CompletableFuture`** quando houver confirmação (ex.: mensagem “decidido para este pedido”) ou em caso de timeout/erro.

Ou seja: uma classe que implemente `ClientLibrary`, fale com os nós por rede, envie o pedido de append e complete o `Future` quando o serviço confirmar (ou falhar).

### 2. Lado servidor (nós) – handler do pedido do cliente

Do lado dos nós, **`append` já está ligado ao Propose**: `InMemoryBlockchainService.append()` chama o `proposer` configurado com `hotStuffNode::propose`. O que falta é **um canal e um protocolo** para o cliente falar com os nós:

- **Formato de mensagem:** definir um formato (ex.: tipo “client request” + string a append + id do pedido) para os nós receberem pedidos de clientes (num porto ou canal separado do consenso, ou multiplexado com um tipo de mensagem distinto).
- **Handler no nó:** quando um nó recebe uma mensagem de “pedido de append” do cliente, deve chamar `blockchainService.append(value)`.
- **Resposta “decidido”:** quando o consenso faz Decide (upcall `onDecide`), o nó precisa de notificar o cliente (ex.: enviar uma mensagem “decidido” com o id do pedido ou o valor). Isto pode exigir associar pedidos em curso a um id e, no upcall, enviar a resposta ao cliente que fez esse pedido (e completar o lado do cliente se for uma biblioteca embebida, ou enviar pela rede).

Ou seja: no nó, um handler que receba “pedido de append”, chame `blockchainService.append(value)` e, quando o valor for decidido, envie uma resposta ao cliente.

### 3. Completar a `ClientApp`

- **Parsing de argumentos:** por exemplo endereços dos nós (host:port), string a fazer append, eventualmente número de pedidos.
- **Instanciar a implementação concreta de `ClientLibrary`** (com essa config).
- **Chamar `clientLibrary.append(string)`** (e opcionalmente `future.get()` ou callbacks para imprimir “sucesso” / “falha”).

### 4. Resumo do fluxo

1. **Cliente** chama `clientLibrary.append("foo")`.
2. A implementação de **ClientLibrary** envia uma mensagem “append foo” (e.g. com id de pedido) para o(s) nó(s).
3. **Nó** recebe a mensagem, chama `blockchainService.append("foo")` → isso dispara `hotStuffNode.propose("foo")`.
4. Consenso corre (HotStuff); quando há **Decide**, o nó (ou vários) recebe o upcall `onDecide("foo")`.
5. O **nó** envia uma resposta ao cliente (ex.: “decidido, pedido X”).
6. A **ClientLibrary** recebe a resposta e completa o `CompletableFuture` associado a esse pedido.

Ficheiros relevantes: `client/ClientLibrary.java` (interface), `client/ClientApp.java` (main do cliente), `blockchain/InMemoryBlockchainService.java` (já tem `setProposer` e `append` que chama o proposer), `server/NodeServer.java` (onde o serviço e o consenso estão ligados).

---

## Build (Maven)

- Compilar e correr testes: `mvn test`
- Empacotar JAR: `mvn package`  
  - O JAR usa `depchain.Main` como `Main-Class`.

Estrutura Maven habitual: `src/main/java`, `src/test/java`.

---

## Layout do código

```
src/main/java/depchain/
  Main                  – ponto de entrada
  config/               – SystemConfig, NodeInfo (membros estáticos e chaves)
  network/
    udp/                – UdpEndpoint, UdpClient, UdpServer
    fairloss/           – FairLossLink, BasicFairLossLink
    stubborn/           – StubbornLink, BasicStubbornLink
    authenticated/      – AuthenticatedPerfectLink, BasicAuthenticatedPerfectLink
    AplMultiplexer      – 0=consensus, 1=heartbeat; ConsensusNetwork
  failure/              – FailureDetector, SimpleTimeoutFailureDetector
  consensus/hotstuff/   – HotStuffNode, Block, Proposal, Vote, QuorumCertificate, LeaderElection
  broadcast/            – QuorumTracker
  failure/              – FailureDetector (interface)
  crypto/               – CryptoProvider (interface)
  blockchain/           – BlockchainService, InMemoryBlockchainService
  client/               – ClientLibrary (interface), ClientApp
  server/               – NodeServer (bootstrap do nó)
  simulator/            – NetworkSimulator, ByzantineBehavior (placeholders para testes)
src/test/java/          – testes por camada (ex.: BasicFairLossLinkTest, InMemoryBlockchainServiceTest)
```

---

## Notas

- A rede deve usar **UDP** como indicado no enunciado; não se assume TLS nem canais seguros.
- O “gap” entre o interface do cliente (`<append, string>`) e o interface BFT (Init, Propose, Decide) deve ser resolvido no vosso desenho (por exemplo no serviço de blockchain e na biblioteca de cliente).
- O esqueleto deve ser estendido com a vossa implementação original para cumprir todos os requisitos da etapa 1.
