package xyz.kuailemao.service;

import reactor.core.publisher.Flux;
import xyz.kuailemao.domain.entity.AiMessage;
import xyz.kuailemao.domain.entity.AiSession;
import java.util.List;

public interface AiService {

    // 创建会话
    AiSession createSession(AiSession session);

    // 获取会话列表
    List<AiSession> getSessionList();

    // 获取会话详情
    AiSession getSessionById(Long id);

    // 更新会话标题
    void updateSessionTitle(Long id, String title);

    // 删除会话
    void deleteSession(Long id);

    // 带记忆聊天（同步，保留给非流式场景）
    String chatWithMemory(Long sessionId, String userMessage);

    // 确保会话存在且属于当前用户（不存在则自动创建）
    AiSession ensureSessionForChat(Long sessionId, Long userId);

    // 保存用户消息（在请求线程上调用，流式开始前落库）
    void saveUserMessage(Long sessionId, String content);

    // 流式 AI 回复：返回 token 增量流（不依赖 SecurityContext，userId 需在请求线程上提前解析）
    Flux<String> streamAiReply(Long sessionId, String content);

    // 流式结束：保存 AI 完整回复、更新会话预览，首次对话时异步生成标题
    void completeAiReply(Long sessionId, String userMessage, String fullReply);

    // 获取消息历史
    List<AiMessage> getMessagesBySessionId(Long sessionId);
}
