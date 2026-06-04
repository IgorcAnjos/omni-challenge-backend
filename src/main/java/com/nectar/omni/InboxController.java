package com.nectar.omni;

import com.nectar.omni.Dtos.ConversationSummary;
import com.nectar.omni.Dtos.InboundRequest;
import com.nectar.omni.Dtos.MessageView;
import com.nectar.omni.Dtos.SendReplyRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api")
class InboxController {

    private final InboxService service;

    InboxController(InboxService service) {
        this.service = service;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void handleNotFound() {}

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter events() {
        return service.subscribe();
    }

    @GetMapping("/conversations")
    List<ConversationSummary> conversations() {
        return service.listConversations();
    }

    @GetMapping("/conversations/{id}/messages")
    List<MessageView> messages(@PathVariable Long id) {
        return service.getMessages(id);
    }

    @PostMapping("/conversations/{id}/messages")
    MessageView reply(@PathVariable Long id, @Valid @RequestBody SendReplyRequest req) {
        return service.sendReply(id, req.text());
    }

    @PatchMapping("/conversations/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@PathVariable Long id) {
        service.markAsRead(id);
    }

    /** Simula o provedor entregando uma mensagem recebida. */
    @PostMapping("/webhooks/inbound")
    MessageView inbound(@Valid @RequestBody InboundRequest req) {
        return service.ingest(req);
    }
}
