package com.nx036.dropshipping.messaging.application.usecase;

import com.nx036.dropshipping.messaging.application.chat.ChatAnswer;
import com.nx036.dropshipping.messaging.application.chat.ChatContext;

/** Conversación con el asistente de la tienda. */
public interface ChatUseCase {

    /**
     * Responde a un mensaje dentro de una conversación.
     *
     * @param conversationId conversación en curso, o {@code null} para empezar una
     */
    ChatAnswer ask(String conversationId, String message, ChatContext context);
}
