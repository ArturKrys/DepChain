# DepChain – Etapa 1 (Sistemas de Elevada Confiabilidade)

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

- **Crypto (Step 3):** `JavaCryptoProvider` (RSA) para a APL; interfaces `CryptoProvider` e `FailureDetector` para Steps 4–5.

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

2. **Step 4 – Deteção de falhas (crash)**  
   - Implementar uma instância concreta de `FailureDetector` (ex.: baseada em timeouts/heartbeats).  
   - Integrar no arranque e na lógica do nó (ex.: em `NodeServer` / `HotStuffNode`).

3. **Step 5 – Processos bizantinos**  
   - Implementar `CryptoProvider` com Java Crypto API (e opcionalmente assinaturas de limiar, e.g. [weavechain/threshold-sig](https://github.com/weavechain/threshold-sig)).  
   - Garantir que o consenso e a rede usam assinaturas e verificação para tolerar nós bizantinos.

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
