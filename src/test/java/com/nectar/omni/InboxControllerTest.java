package com.nectar.omni;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class InboxControllerTest {

    @Autowired MockMvc mvc;
    @Autowired EntityManagerFactory emf;
    @Autowired StubProviderClient stubProviderClient;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void resetStub() {
        stubProviderClient.shouldFail = false;
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        StubProviderClient stubProviderClient() {
            return new StubProviderClient();
        }
    }

    // --- SSE ---

    @Test
    void getEventsRetornaTextEventStream() throws Exception {
        mvc.perform(get("/api/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted());
    }

    // --- S1: B6 — 404 para conversa inexistente ---

    @Test
    void conversaInexistenteGetMensagensRetorna404() throws Exception {
        mvc.perform(get("/api/conversations/9999/messages"))
                .andExpect(status().isNotFound());
    }

    @Test
    void conversaInexistentePostRespostaRetorna404() throws Exception {
        mvc.perform(post("/api/conversations/9999/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"oi\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void conversaValidaGetMensagensRetorna200() throws Exception {
        mvc.perform(get("/api/conversations/1/messages"))
                .andExpect(status().isOk());
    }

    @Test
    void abrirConversaGetMensagensNaoZeraUnreadCount() throws Exception {
        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].unreadCount").value(4));

        mvc.perform(get("/api/conversations/1/messages"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].unreadCount").value(4));
    }

    @Test
    void patchReadZeraUnreadCount() throws Exception {
        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].unreadCount").value(4));

        mvc.perform(patch("/api/conversations/1/read"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].unreadCount").value(0));
    }

    @Test
    void patchReadConversaInexistenteRetorna404() throws Exception {
        mvc.perform(patch("/api/conversations/9999/read"))
                .andExpect(status().isNotFound());
    }

    @Test
    void patchReadIdempotente() throws Exception {
        mvc.perform(patch("/api/conversations/1/read"))
                .andExpect(status().isNoContent());

        mvc.perform(patch("/api/conversations/1/read"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].unreadCount").value(0));
    }

    // --- S2: B2 — Ordenacao cronologica por sentAt ---

    @Test
    void mensagensDaConversaUmOrdenadosPorSentAt() throws Exception {
        mvc.perform(get("/api/conversations/1/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (int i = 0; i < nodes.size() - 1; i++) {
                        String t1 = nodes.get(i).get("sentAt").asText();
                        String t2 = nodes.get(i + 1).get("sentAt").asText();
                        if (t1.compareTo(t2) > 0) {
                            throw new AssertionError("sentAt fora de ordem: " + t1 + " > " + t2);
                        }
                    }
                });
    }

    @Test
    void segundaMensagemCronologicaDeConversaUmEhNumeroDoPedido() throws Exception {
        mvc.perform(get("/api/conversations/1/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[1].text").value("numero do pedido: 4421"));
    }

    // --- S3: B1 — DeliveryStatus FAILED quando provedor falha ---

    @Test
    void envioComProvedorFalhando_retornaDeliveryStatusFailed() throws Exception {
        stubProviderClient.shouldFail = true;

        mvc.perform(post("/api/conversations/1/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"oi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryStatus").value("FAILED"));
    }

    @Test
    void envioComProvedorOk_retornaDeliveryStatusSent() throws Exception {
        mvc.perform(post("/api/conversations/1/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"oi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryStatus").value("SENT"));
    }

    // --- S4: B4 — lastMessageAt nao retroage ---

    @Test
    void mensagemComSentAtFuturoAtualizaLastMessageAt() throws Exception {
        String futuro = Instant.now().plus(2, ChronoUnit.HOURS).toString();

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                                "\"externalId\":\"s4-futuro-001\",\"text\":\"msg futura\",\"sentAt\":\"" + futuro + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].lastMessageAt").value(futuro));
    }

    @Test
    void mensagemComSentAtPassadoNaoRetroageLastMessageAt() throws Exception {
        String[] lastBefore = {null};
        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            lastBefore[0] = node.get("lastMessageAt").asText();
                        }
                    }
                });

        String passado = Instant.now().minus(5, ChronoUnit.HOURS).toString();

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                                "\"externalId\":\"s4-passado-001\",\"text\":\"msg atrasada\",\"sentAt\":\"" + passado + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            String lastAfter = node.get("lastMessageAt").asText();
                            if (!lastBefore[0].equals(lastAfter)) {
                                throw new AssertionError("lastMessageAt retroagiu: era " + lastBefore[0] + ", ficou " + lastAfter);
                            }
                        }
                    }
                });
    }

    @Test
    void mensagemAtrasadaNaoAlteraOrdemDaLista() throws Exception {
        String[] ordemAntes = {null};
        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    StringBuilder sb = new StringBuilder();
                    for (JsonNode node : nodes) {
                        sb.append(node.get("id").asLong()).append(",");
                    }
                    ordemAntes[0] = sb.toString();
                });

        String muitoPassado = Instant.now().minus(10, ChronoUnit.HOURS).toString();

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                                "\"externalId\":\"s4-ordem-001\",\"text\":\"msg ordem\",\"sentAt\":\"" + muitoPassado + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    StringBuilder sb = new StringBuilder();
                    for (JsonNode node : nodes) {
                        sb.append(node.get("id").asLong()).append(",");
                    }
                    if (!ordemAntes[0].equals(sb.toString())) {
                        throw new AssertionError("Ordem da lista mudou: era " + ordemAntes[0] + ", ficou " + sb);
                    }
                });
    }

    // --- S5: B3 — Idempotencia do webhook por externalId ---

    @Test
    void doisPostsComMesmoExternalIdRetornamMesmoId() throws Exception {
        String payload = "{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                "\"externalId\":\"test-idem-001\",\"text\":\"mensagem idem\"}";

        String[] ids = {null, null};

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(result -> {
                    ids[0] = mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
                });

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(result -> {
                    ids[1] = mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
                    if (!ids[0].equals(ids[1])) {
                        throw new AssertionError("IDs diferentes: " + ids[0] + " vs " + ids[1]);
                    }
                });
    }

    @Test
    void doisPostsComMesmoExternalIdNaoCriaDuplicataNaThread() throws Exception {
        String texto = "mensagem-sem-duplicata";
        String payload = "{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                "\"externalId\":\"test-idem-002\",\"text\":\"" + texto + "\"}";

        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload));
        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload));

        mvc.perform(get("/api/conversations/1/messages"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    int count = 0;
                    for (JsonNode node : nodes) {
                        if (texto.equals(node.get("text").asText())) count++;
                    }
                    if (count != 1) {
                        throw new AssertionError("Esperado 1 mensagem com texto '" + texto + "', encontrado: " + count);
                    }
                });
    }

    @Test
    void doisPostsComMesmoExternalIdNaoDobramUnreadCount() throws Exception {
        int[] unreadAntes = {-1};
        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            unreadAntes[0] = node.get("unreadCount").asInt();
                        }
                    }
                });

        String payload = "{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                "\"externalId\":\"test-idem-003\",\"text\":\"unread test\"}";

        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload));
        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload));

        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            int unreadDepois = node.get("unreadCount").asInt();
                            int esperado = unreadAntes[0] + 1;
                            if (unreadDepois != esperado) {
                                throw new AssertionError("unreadCount esperado " + esperado + ", encontrado " + unreadDepois);
                            }
                        }
                    }
                });
    }

    @Test
    void postsSemExternalIdCriamMensagensDistintas() throws Exception {
        String payload = "{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                "\"text\":\"sem external id\"}";

        String[] ids = {null, null};

        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(result -> {
                    ids[0] = mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
                });

        mvc.perform(post("/api/webhooks/inbound").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(result -> {
                    ids[1] = mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
                    if (ids[0].equals(ids[1])) {
                        throw new AssertionError("Esperava IDs distintos sem externalId, ambos: " + ids[0]);
                    }
                });
    }

    // --- S6: B5 — N+1 queries em listConversations ---

    @Test
    void previewCorretoParaConversasDeSeed() throws Exception {
        mvc.perform(get("/api/conversations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id==1)].lastMessagePreview").value("Podem verificar?"))
                .andExpect(jsonPath("$[?(@.id==2)].lastMessagePreview").value("quero trocar um produto"))
                .andExpect(jsonPath("$[?(@.id==3)].lastMessagePreview").value("Queria a segunda via do boleto"));
    }

    @Test
    void previewAtualizaAposNovasMensagemInboundMaisRecente() throws Exception {
        String futuro = Instant.now().plus(3, ChronoUnit.HOURS).toString();

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                                "\"externalId\":\"s6-preview-001\",\"text\":\"preview-test\",\"sentAt\":\"" + futuro + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].lastMessagePreview").value("preview-test"));
    }

    @Test
    void previewNaoMudaComMensagemAtrasada() throws Exception {
        String[] previewAntes = {null};
        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            previewAntes[0] = node.get("lastMessagePreview").asText();
                        }
                    }
                });

        String muitoPassado = Instant.now().minus(10, ChronoUnit.HOURS).toString();

        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\"," +
                                "\"contactIdentity\":\"+5511999998888\",\"contactName\":\"Maria Souza\"," +
                                "\"externalId\":\"s6-preview-atrasada-001\",\"text\":\"msg atrasada preview\",\"sentAt\":\"" + muitoPassado + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(result -> {
                    JsonNode nodes = mapper.readTree(result.getResponse().getContentAsString());
                    for (JsonNode node : nodes) {
                        if (node.get("id").asLong() == 1) {
                            String previewDepois = node.get("lastMessagePreview").asText();
                            if (!previewAntes[0].equals(previewDepois)) {
                                throw new AssertionError("Preview mudou indevidamente: era '" + previewAntes[0] + "', ficou '" + previewDepois + "'");
                            }
                        }
                    }
                });
    }

    @Test
    void previewAtualizaAposSendReply() throws Exception {
        mvc.perform(post("/api/conversations/1/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"reply-preview-test\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/conversations"))
                .andExpect(jsonPath("$[?(@.id==1)].lastMessagePreview").value("reply-preview-test"));
    }

    @Test
    void listConversacoesExecutaExatamenteUmaQuerySQL() throws Exception {
        SessionFactory sf = emf.unwrap(SessionFactory.class);
        sf.getStatistics().clear();

        mvc.perform(get("/api/conversations")).andExpect(status().isOk());

        long queryCount = sf.getStatistics().getQueryExecutionCount();
        if (queryCount != 1) {
            throw new AssertionError("Esperado 1 query, executadas: " + queryCount);
        }
    }

    // --- G1: Validação do payload do webhook ---

    @Test
    void webhookSemProviderRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\",\"text\":\"oi\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookProviderBrancoRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"   \",\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\",\"text\":\"oi\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookSemChannelAccountRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"contactIdentity\":\"+5511999998888\",\"text\":\"oi\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookSemContactIdentityRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\",\"text\":\"oi\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookSemTextRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookTextBrancoRetorna400() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\",\"text\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void webhookSemExternalIdEhPermitido() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\",\"text\":\"campo opcional ok\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void webhookSemSentAtEhPermitido() throws Exception {
        mvc.perform(post("/api/webhooks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"zap\",\"channelAccount\":\"loja-oficial\",\"contactIdentity\":\"+5511999998888\",\"text\":\"campo opcional ok\"}"))
                .andExpect(status().isOk());
    }
}
