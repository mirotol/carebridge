package io.github.mirotol.carebridge.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

@WebMvcTest(Hl7HttpController.class)
class Hl7HttpControllerTest {

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageStore messages;

    @Test
    void acceptsAMessageOfExactlyTheMaximumSize() throws Exception {
        when(messages.save(any()))
                .thenReturn(new InboundMessage(UUID.randomUUID(), MessageStatus.RECEIVED, Instant.EPOCH));

        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2")
                        .content(new byte[Hl7HttpController.MAX_MESSAGE_BYTES]))
                .andExpect(status().isAccepted());
    }

    @Test
    void refusesALargerMessageWithoutSavingIt() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2")
                        .content(new byte[Hl7HttpController.MAX_MESSAGE_BYTES + 1]))
                .andExpect(status().isContentTooLarge());
        verifyNoInteractions(messages);
    }

    @Test
    void refusesAnEmptyMessage() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(messages);
    }

    @Test
    void refusesOtherContentTypes() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/json").content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(messages);
    }
}
