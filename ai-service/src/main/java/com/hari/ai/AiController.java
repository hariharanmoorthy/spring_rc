package com.hari.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ai")
public class AiController {

    public record AskRequest(@NotBlank @Size(max = 1000) String question, String conversationId) {}

    public record AskResponse(String answer, String conversationId) {}

    private final ChatClient chatClient;

    public AiController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @PostMapping("/ask")
    public AskResponse ask(@Valid @RequestBody AskRequest req) {
        String conv = (req.conversationId() == null || req.conversationId().isBlank())
                ? java.util.UUID.randomUUID().toString() : req.conversationId();
        String answer = chatClient.prompt()
                .user(req.question())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conv))
                .call()
                .content();
        return new AskResponse(answer, conv);
    }
}

