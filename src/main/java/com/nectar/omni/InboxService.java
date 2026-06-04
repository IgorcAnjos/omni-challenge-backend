package com.nectar.omni;

import com.nectar.omni.Dtos.ConversationSummary;
import com.nectar.omni.Dtos.InboundRequest;
import com.nectar.omni.Dtos.MessageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Regras da caixa de entrada: recebimento de mensagens (inbound), envio de
 * respostas (outbound) e consultas para a tela do atendente.
 */
@Service
class InboxService {

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final ProviderClient providerClient;
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    InboxService(ConversationRepository conversations, MessageRepository messages, ProviderClient providerClient) {
        this.conversations = conversations;
        this.messages = messages;
        this.providerClient = providerClient;
    }

    SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(Long.MAX_VALUE);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitters.add(emitter);
        return emitter;
    }

    void broadcast(String eventName, Object payload) {
        List<SseEmitter> dead = new ArrayList<>();
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException e) {
                dead.add(emitter);
            }
        }
        emitters.removeAll(dead);
    }

    Dtos.ConversationSummary getConversationSummary(Long conversationId) {
        Conversation c = conversations.findById(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found: " + conversationId));
        return new Dtos.ConversationSummary(
                c.getId(), c.getProvider(), c.getChannelAccount(),
                c.getContactName(), c.getContactIdentity(),
                c.getUnreadCount(), c.getLastMessageAt(), c.getLastMessagePreview());
    }

    // --- Recebimento (webhook) ---

    @Transactional
    public MessageView ingest(InboundRequest req) {
        if (req.externalId() != null) {
            Optional<Message> existing = messages.findByExternalId(req.externalId());
            if (existing.isPresent()) {
                return MessageView.of(existing.get());
            }
        }

        Conversation conversation = conversations
                .findByProviderAndChannelAccountAndContactIdentity(req.provider(), req.channelAccount(), req.contactIdentity())
                .orElseGet(() -> conversations.save(new Conversation(
                        req.provider(), req.channelAccount(), req.contactIdentity(), req.contactName())));

        Message message = new Message();
        message.setExternalId(req.externalId());
        message.setConversationId(conversation.getId());
        message.setDirection(Direction.INBOUND);
        message.setText(req.text());
        message.setSentAt(req.sentAt() != null ? req.sentAt() : Instant.now());
        message.setReceivedAt(Instant.now());
        message.setDeliveryStatus(DeliveryStatus.SENT);
        messages.save(message);

        conversation.setUnreadCount(conversation.getUnreadCount() + 1);
        if (conversation.getLastMessageAt() == null
                || message.getSentAt().isAfter(conversation.getLastMessageAt())) {
            conversation.setLastMessageAt(message.getSentAt());
            conversation.setLastMessagePreview(message.getText());
        }
        conversations.save(conversation);

        return MessageView.of(message);
    }

    // --- Consultas ---

    public List<ConversationSummary> listConversations() {
        List<ConversationSummary> result = new ArrayList<>();
        for (Conversation c : conversations.findAllByOrderByLastMessageAtDesc()) {
            result.add(new ConversationSummary(
                    c.getId(), c.getProvider(), c.getChannelAccount(), c.getContactName(),
                    c.getContactIdentity(), c.getUnreadCount(), c.getLastMessageAt(),
                    c.getLastMessagePreview()));
        }
        return result;
    }

    public List<MessageView> getMessages(Long conversationId) {
        conversations.findById(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversa nao encontrada: " + conversationId));

        List<MessageView> result = new ArrayList<>();
        for (Message m : messages.findByConversationIdOrderBySentAtAsc(conversationId)) {
            result.add(MessageView.of(m));
        }
        return result;
    }

    @Transactional
    void markAsRead(Long conversationId) {
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found: " + conversationId));
        conversation.setUnreadCount(0);
        conversations.save(conversation);
    }

    // --- Envio ---

    @Transactional
    public MessageView sendReply(Long conversationId, String text) {
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversa nao encontrada: " + conversationId));

        Message message = new Message();
        message.setConversationId(conversationId);
        message.setDirection(Direction.OUTBOUND);
        message.setText(text);
        message.setSentAt(Instant.now());
        message.setReceivedAt(Instant.now());
        message.setDeliveryStatus(DeliveryStatus.PENDING);
        messages.save(message);

        try {
            providerClient.send(conversation.getProvider(), conversation.getContactIdentity(), text);
            message.setDeliveryStatus(DeliveryStatus.SENT);
        } catch (Exception e) {
            message.setDeliveryStatus(DeliveryStatus.FAILED);
        }

        conversation.setLastMessageAt(message.getSentAt());
        conversation.setLastMessagePreview(text);
        conversations.save(conversation);

        return MessageView.of(message);
    }
}

/**
 * Cliente mock do provedor de saida. Em producao bateria na API do
 * WhatsApp/Instagram/etc.
 */
@Component
class ProviderClient {

    private static final Logger log = LoggerFactory.getLogger(ProviderClient.class);

    void send(String provider, String toIdentity, String text) {
        if (ThreadLocalRandom.current().nextInt(100) < 30) {
            log.warn("[provider:{}] falha ao enviar para {}", provider, toIdentity);
            throw new IllegalStateException("Provedor " + provider + " indisponivel");
        }
        log.info("[provider:{}] enviado para {}: {}", provider, toIdentity, text);
    }
}
