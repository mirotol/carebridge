package io.github.mirotol.carebridge.ingestion;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

@WebMvcTest(RetryController.class)
class RetryControllerTest {

    private static final UUID ID = UUID.randomUUID();

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageIntake intake;

    @Test
    void showsHowTheAttemptWent() throws Exception {
        when(intake.retry(ID)).thenReturn(Optional.of(new InboundMessage(
                ID, MessageStatus.RETRY_PENDING, Instant.EPOCH, null, "hospital-a", "MSG1", null, List.of())));

        http.perform(post("/api/messages/{id}/retry", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETRY_PENDING"));
    }

    @Test
    void explainsARefusal() throws Exception {
        when(intake.retry(ID)).thenThrow(new RestartRefusedException("the reason"));

        http.perform(post("/api/messages/{id}/retry", ID))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("the reason"));
    }

    @Test
    void doesNotKnowTheMessage() throws Exception {
        when(intake.retry(ID)).thenReturn(Optional.empty());

        http.perform(post("/api/messages/{id}/retry", ID)).andExpect(status().isNotFound());
    }
}
