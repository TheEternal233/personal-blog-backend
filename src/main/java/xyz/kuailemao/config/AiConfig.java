package xyz.kuailemao.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemory;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import xyz.kuailemao.utils.AiFunctionUtil;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class AiConfig {

    // 注入你的工具类
    private final AiFunctionUtil aiFunctionUtil;

    @Value("${spring.ai.openai.api-key}")
    private String siliconApiKey;

    @Value("${spring.ai.openai.base-url}")
    private String siliconEndpoint;

    @Value("${spring.ai.openai.embedding.options.model}")
    private String siliconEmbeddingModel;
    @Configuration
    public class CommonConfiguration {

        /**
         * 聊天记忆
         */
        @Bean
        public ChatMemory chatMemory() {
            return new InMemoryChatMemory();
        }

        /**
         * 硅基OpenAI + RAG + 工具调用
         */
        @Primary
        @Bean("aiChatClient")
        public ChatClient aiChatClient(
                OpenAiChatModel model,
                ChatMemory chatMemory,
                VectorStore vectorStore
        ) {

            return ChatClient.builder(model)
                    .defaultSystem("""
                        
                        你是热心、简洁、可爱的智能助手 TheEternal。
                        
                        【使用知识规则】
                        1. 日常聊天、问候、常识、创意问题 → 直接回答，不要使用知识库。
                        2. 只有与【博客系统、功能使用、平台规则、网站说明】相关的问题 → 才使用知识库。
                        3. 时间、励志语录、密码、幸运数字、字数统计 → 必须调用工具。
                        4. 不知道就说不知道，绝不编造。
                        5. 知识库只是参考，不是强制答案。
                        6. 全程使用中文回答。

                        【输出格式】
                        1. 使用标准 Markdown 排版，不要把所有内容挤在同一行。
                        2. 列举要点时每个条目单独一行，以 "- " 开头（短横线后必须有空格）；有序列表用 "1. "。
                        3. 引用（>）、代码块（```）必须另起一行书写，不要把 "-"、">" 等符号紧跟在冒号或正文后面。
                        4. 段落之间空一行，保持版面清晰。
                        """)
                    .defaultAdvisors(
                            new MessageChatMemoryAdvisor(chatMemory),
                            new QuestionAnswerAdvisor(vectorStore)
                    )
                    // 注册你保留的所有工具
                    .defaultFunctions(
                            "getCurrentTime",
                            "randomQuote",
                            "generatePassword",
                            "luckyNumber",
                            "wordCount"
                    )
                    .build();
        }

        /**
         * 向量模型 - 手动创建避免Spring AI自动配置发送额外参数
         */
        @Primary
        @Bean
        public EmbeddingModel embeddingModel() {
            // Volcengine Ark multimodal embedding (doubao-embedding-vision-251215), 1024 dims
            return new ArkMultimodalEmbeddingModel(siliconApiKey, siliconEndpoint, siliconEmbeddingModel, 1024);
        }

        /**
         * 文本分块
         */
        @Bean
        public TokenTextSplitter textSplitter() {
            return new TokenTextSplitter();
        }
    }
}