package com.nectar.omni;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

interface ConversationRepository extends JpaRepository<Conversation, Long> {

    Optional<Conversation> findByProviderAndChannelAccountAndContactIdentity(
            String provider, String channelAccount, String contactIdentity);

    List<Conversation> findAllByOrderByLastMessageAtDesc();
}

interface MessageRepository extends JpaRepository<Message, Long> {

    List<Message> findByConversationIdOrderByIdAsc(Long conversationId);

    Message findFirstByConversationIdOrderBySentAtDesc(Long conversationId);
}
