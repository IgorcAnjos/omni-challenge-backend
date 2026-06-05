# Omni Challenge — Backend

API de apoio ao desafio técnico. Backend de uma plataforma de atendimento (simplificado): mensagens chegam por webhook, são agrupadas em conversas e o atendente responde.

Trate-o como um código de produção que você **herdou de outro time**: você vai consumi-lo no front e dar manutenção nele.

## Requisitos

- Java 17+
- Maven 3.9+ (ou o wrapper da sua IDE)

## Como rodar

```bash
mvn spring-boot:run
```

Sobe em `http://localhost:8080`. Banco H2 em memória, recriado a cada boot, já com dados de exemplo.

- Console do H2: `http://localhost:8080/h2-console` (JDBC URL `jdbc:h2:mem:omni`, user `sa`, sem senha).

## API

`GET /api/conversations` — lista conversas ordenadas pela última mensagem, com `unreadCount` e `lastMessagePreview`.

`GET /api/conversations/{id}/messages` — mensagens da conversa em ordem cronológica (`sentAt ASC`). Operação de leitura pura — não altera estado. Retorna `404` se o id não existir.

`POST /api/conversations/{id}/messages` — envia resposta do atendente. Passa por um provedor de saída simulado. O campo `deliveryStatus` reflete o resultado: `SENT` se o provedor confirmou, `FAILED` se falhou. Retorna `404` se o id não existir.
```json
{ "text": "Olá! Vou verificar agora." }
```

`PATCH /api/conversations/{id}/read` — marca a conversa como lida (zera `unreadCount`). Retorna `204 No Content`. Operação idempotente: chamar mais de uma vez tem o mesmo efeito. Dispara `conversation-updated` via SSE. Retorna `404` se o id não existir.

`GET /api/events` — stream SSE. Mantém a conexão aberta e entrega eventos nomeados ao cliente conforme o estado muda. Reconexão automática pelo protocolo (sem biblioteca necessária no cliente). Dois eventos:

| Evento | Payload | Quando é disparado |
|---|---|---|
| `conversation-updated` | `ConversationSummary` da conversa afetada | Após inbound, reply ou mark-as-read |
| `message-added` | `{ conversationId, message }` | Após inbound ou reply |

`POST /api/webhooks/inbound` — simula uma mensagem recebida chegando. Use para injetar mensagens enquanto desenvolve. O endpoint é **idempotente por `externalId`**: reenviar o mesmo evento retorna a mensagem original sem criar duplicata nem incrementar `unreadCount`.
```json
{
  "provider": "zap",
  "externalId": "evt-9001",
  "channelAccount": "loja-oficial",
  "contactIdentity": "+5511999998888",
  "contactName": "Maria Souza",
  "text": "Oi de novo",
  "sentAt": "2026-06-01T14:32:05Z"
}
```

Veja `requests.http` para exemplos prontos.

## Testes

```bash
# Rodar todos os testes
mvn test

# Rodar apenas a suite de integração
mvn test -Dtest=InboxControllerTest

# Rodar um teste específico pelo nome do método
mvn test -Dtest=InboxControllerTest#conversaInexistenteGetMensagensRetorna404
```

Os testes usam `@SpringBootTest` + `MockMvc` com banco H2 em memória. Cada teste recebe um contexto isolado (banco recriado e seed recarregado), portanto podem ser executados em qualquer ordem e de forma independente.

### Relatório de cobertura

Ao executar `mvn test`, o JaCoCo gera automaticamente um relatório de cobertura em:

```
target/site/jacoco/index.html
```

Abra esse arquivo no navegador para visualizar a cobertura por linha, branch e método de todas as classes do pacote `com.nectar.omni`.

## Estrutura

```
OmniApplication.java   main, CORS e carga de dados de exemplo
Model.java             entidades (Conversation, Message) e enums
                         Conversation: inclui lastMessagePreview
                         Message: externalId com constraint unique
Repositories.java      repositorios Spring Data
Dtos.java              objetos de entrada/saida da API
InboxService.java      regras: ingestao, envio, consultas (+ ProviderClient mock)
InboxController.java   endpoints REST
```
