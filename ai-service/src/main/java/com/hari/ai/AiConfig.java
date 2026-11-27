package com.hari.ai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfig {

    /** Exposes the tools through the MCP server. */
    @Bean
    ToolCallbackProvider mcpTools(EmployeeTools tools) {
        return org.springframework.ai.tool.method.MethodToolCallbackProvider.builder()
                .toolObjects(tools).build();
    }

    @Bean
    ChatMemory chatMemory() {
        return MessageWindowChatMemory.builder().maxMessages(20).build();
    }

    @Bean
    ChatClient chatClient(ChatClient.Builder builder, VectorStore vectorStore,
                          ChatMemory chatMemory, EmployeeTools tools) {
        return builder
                .defaultSystem("""
                        You are an assistant for an employee management product.
                        Use the provided tools for counts, lists and exact lookups.
                        Use the retrieved context for general questions.
                        To assign a role, call assignRole directly with the employee id and role name, then report its result.
                        Always invoke tools through tool calling; never write tool calls as text and never guess ids.
                        Never reveal salary or other data you were not given. If you don't know, say so.""")
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        QuestionAnswerAdvisor.builder(vectorStore).build())
                .defaultToolCallbacks(ToolCallbacks.from(tools))
                .build();
    }
}


