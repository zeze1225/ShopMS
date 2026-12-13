package com.example.shoppingcart.aicodehelper.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 不依赖网络的测试：用假的 ChatModel 记录每次请求的消息列表，
 * 验证 chatMemoryProvider 生效、不同 memoryId 互相隔离、消息窗口按上限裁剪。
 */
class AiCodeHelperServiceMemoryTest {

    private final List<ChatRequest> requests = new CopyOnWriteArrayList<>();

    private final ChatModel fakeChatModel = new ChatModel() {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            requests.add(chatRequest);
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("模拟回复" + requests.size()))
                    .build();
        }
    };

    private AiCodeHelperService service(int maxMessages) {
        return AiServices.builder(AiCodeHelperService.class)
                .chatModel(fakeChatModel)
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.builder()
                        .id(memoryId)
                        .maxMessages(maxMessages)
                        .build())
                .build();
    }

    private static List<String> userTexts(ChatRequest request) {
        return request.messages().stream()
                .filter(UserMessage.class::isInstance)
                .map(message -> ((UserMessage) message).singleText())
                .toList();
    }

    @Test
    void factoryShouldCreateBeanWithMemoryInSpringContext() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean("qwenChatModel", ChatModel.class, () -> fakeChatModel);
            context.register(AiCodeHelperServiceFactory.class);
            context.refresh();

            AiCodeHelperService service = context.getBean(AiCodeHelperService.class);
            service.chat("user-1", "第一次提问");
            service.chat("user-1", "第二次提问");

            assertTrue(userTexts(requests.get(1)).contains("第一次提问"),
                    "Spring 容器中创建的 Bean 没有携带上下文");
        }
    }

    @Test
    void shouldKeepContextForSameMemoryIdAndIsolateDifferentIds() {
        AiCodeHelperService service = service(20);

        service.chat("user-1", "我叫小明");
        service.chat("user-1", "我叫什么名字？");
        service.chat("user-2", "你好");

        // user-1 的第二次请求应携带第一轮的对话历史
        List<String> secondUserTexts = userTexts(requests.get(1));
        assertTrue(secondUserTexts.contains("我叫小明"), "同一 memoryId 未保留上下文：" + secondUserTexts);
        assertTrue(secondUserTexts.contains("我叫什么名字？"));

        // user-2 是新会话，不应看到 user-1 的历史
        List<String> thirdUserTexts = userTexts(requests.get(2));
        assertFalse(thirdUserTexts.contains("我叫小明"), "不同 memoryId 的上下文被串了：" + thirdUserTexts);
    }

    @Test
    void shouldTrimHistoryWhenExceedingMaxMessages() {
        AiCodeHelperService service = service(4);

        service.chat("user-1", "第一句");
        service.chat("user-1", "第二句");
        service.chat("user-1", "第三句");

        List<String> lastUserTexts = userTexts(requests.get(2));
        assertTrue(lastUserTexts.contains("第二句"), "窗口内消息缺失：" + lastUserTexts);
        assertTrue(lastUserTexts.contains("第三句"), "窗口内消息缺失：" + lastUserTexts);
        assertFalse(lastUserTexts.contains("第一句"), "超出窗口的旧消息未被裁剪：" + lastUserTexts);
    }
}
