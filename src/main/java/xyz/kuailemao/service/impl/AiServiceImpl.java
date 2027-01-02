package xyz.kuailemao.service.impl;

import cn.hutool.core.collection.CollUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.AbstractChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import xyz.kuailemao.domain.entity.AiMessage;
import xyz.kuailemao.domain.entity.AiSession;
import xyz.kuailemao.mapper.AiMessageMapper;
import xyz.kuailemao.mapper.AiSessionMapper;
import xyz.kuailemao.mapper.UserMapper;
import xyz.kuailemao.service.AiService;
import xyz.kuailemao.utils.SecurityUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import reactor.core.publisher.Flux;

@Slf4j
@Service
public class AiServiceImpl implements AiService {

    @Resource(name = "aiChatClient")
    private ChatClient aiChatClient;

    @Resource
    private ChatMemory chatMemory;

    @Resource
    private UserMapper userMapper;
    @Resource
    private AiSessionMapper aiSessionMapper;

    @Resource
    private AiMessageMapper aiMessageMapper;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    // ===================== redis常量 =====================
    private static final String REDIS_CHAT_PREFIX = "ai:chat:";
    private static final long REDIS_EXPIRE = 3600 *24*7;
    // 早期新会话统一写入的占位预览，列表查询时用最近消息回填
    private static final String LEGACY_DEFAULT_PREVIEW = "嗨，你好呀！有什么可以帮到你的吗？";
    private static final int PREVIEW_MAX_LENGTH = 50;
    private static final int TITLE_MAX_LENGTH = 15;
    @Autowired
    private RedisTemplate<Object, Object> redisTemplate;

    // ===================== 会话管理 =====================
    @Override
    public AiSession createSession(AiSession session) {

        // 从 SecurityContext 获取当前用户 ID（必须已登录，禁止匿名共享 userId=0 会话）
        Long userId = requireLoginUserId();
        session.setUserId(userId);
        session.setPreview(""); // 新会话暂无消息，预览留空由前端展示占位文案
        session.setTitle(""); // 初始标题为空，首次聊天时生成
        session.setCreatedAt(LocalDateTime.now());
        session.setUpdatedAt(LocalDateTime.now());
        aiSessionMapper.insert(session);
        return session;
    }

    @Override
    public List<AiSession> getSessionList() {
        Long userId = requireLoginUserId();
        List<AiSession> sessions = aiSessionMapper.selectList(
                new LambdaQueryWrapper<AiSession>()
                        .eq(AiSession::getUserId, userId)
                        .orderByDesc(AiSession::getUpdatedAt)
                        .orderByDesc(AiSession::getId)
        );
        // 兼容旧数据：早期会话预览是统一占位句，用最近一条消息回填，避免侧边栏预览全部一模一样
        for (AiSession session : sessions) {
            String preview = session.getPreview();
            boolean placeholder = preview == null || preview.isBlank()
                    || LEGACY_DEFAULT_PREVIEW.equals(preview.trim());
            if (!placeholder) {
                continue;
            }
            AiMessage lastMessage = aiMessageMapper.selectOne(
                    new LambdaQueryWrapper<AiMessage>()
                            .eq(AiMessage::getSessionId, session.getId())
                            .orderByDesc(AiMessage::getCreatedAt)
                            .orderByDesc(AiMessage::getId)
                            .last("LIMIT 1")
            );
            String derived = lastMessage == null ? "" : buildPreview(lastMessage.getContent());
            session.setPreview(derived);
            if (!derived.isEmpty() && !derived.equals(preview)) {
                // 只回填预览，不改 updated_at，避免打乱排序
                aiSessionMapper.update(null, new UpdateWrapper<AiSession>()
                        .eq("id", session.getId())
                        .set("preview", derived));
            }
        }
        return sessions;
    }

    @Override
    public AiSession getSessionById(Long id) {
        Long userId = requireLoginUserId();
        return aiSessionMapper.selectOne(
                new LambdaQueryWrapper<AiSession>()
                        .eq(AiSession::getId, id)
                        .eq(AiSession::getUserId, userId)
        );
    }

    @Override
    public void updateSessionTitle(Long id, String title) {
        // 校验归属：只允许修改自己的会话
        requireOwnedSession(id);
        UpdateWrapper<AiSession> wrapper = new UpdateWrapper<>();
        wrapper.eq("id", id)
                .set("title", title)
                .set("updated_at", LocalDateTime.now());
        aiSessionMapper.update(null, wrapper);
    }

    @Override
    public void deleteSession(Long id) {
        // 校验归属：只允许删除自己的会话
        requireOwnedSession(id);
        // 删db
        chatMemory.clear(id.toString());
        aiMessageMapper.delete(new LambdaQueryWrapper<AiMessage>().eq(AiMessage::getSessionId, id));
        aiSessionMapper.deleteById(id);
        // 删redis
        redisTemplate.delete(REDIS_CHAT_PREFIX + id);
    }

    // ===================== 带记忆聊天（同步） =====================
    @Override
    public String chatWithMemory(Long sessionId, String userMessage) {
        Long userId = SecurityUtils.getUserId();
        ensureSessionForChat(sessionId, userId);
        saveUserMessage(sessionId, userMessage);

        String reply = aiChatClient.prompt()
                .user(userMessage)
                .advisors(a -> a.param(
                        "chat_memory_conversation_id",
                        sessionId.toString()
                ))
                .call()
                .content();

        completeAiReply(sessionId, userMessage, reply);
        return reply;
    }

    // ===================== 会话与消息 =====================
    @Override
    public AiSession ensureSessionForChat(Long sessionId, Long userId) {
        // 未登录用户（userId 为空或 0）一律拒绝，避免绕过归属校验
        if (sessionId == null) {
            throw new RuntimeException("会话 ID 不能为空");
        }
        if (userId == null || userId <= 0L) {
            throw new RuntimeException("请先登录后再使用 AI 助手");
        }
        AiSession existSession = aiSessionMapper.selectById(sessionId);
        if (existSession == null) {
            // 会话不存在，自动创建
            AiSession newSession = new AiSession();
            newSession.setId(sessionId);
            newSession.setUserId(userId);
            newSession.setTitle(""); // 初始标题为空，首次聊天时生成
            newSession.setPreview("");
            newSession.setCreatedAt(LocalDateTime.now());
            newSession.setUpdatedAt(LocalDateTime.now());
            aiSessionMapper.insert(newSession);
            existSession = newSession;
        } else if (!userId.equals(existSession.getUserId())) {
            // 会话属于其他用户，拒绝访问
            throw new RuntimeException("无权访问此会话");
        }
        return existSession;
    }

    @Override
    public void saveUserMessage(Long sessionId, String content) {
        saveMessage(sessionId, "user", content);
    }

    // ===================== 流式回复 =====================
    @Override
    public Flux<String> streamAiReply(Long sessionId, String content) {
        return aiChatClient.prompt()
                .user(content)
                .advisors(a -> a.param(
                        "chat_memory_conversation_id",
                        sessionId.toString()
                ))
                .stream()
                .content();
    }

    @Override
    public void completeAiReply(Long sessionId, String userMessage, String fullReply) {
        // lambda 中引用的变量必须是事实最终变量，这里用独立变量接收兜底文案
        final String replyToSave = (fullReply == null || fullReply.isEmpty())
                ? "抱歉，本次没有生成回复，请重试。"
                : fullReply;
        saveMessage(sessionId, "assistant", replyToSave);

        // 更新会话预览与更新时间，让侧边栏展示最新对话内容
        AiSession session = aiSessionMapper.selectById(sessionId);
        if (session == null) {
            return;
        }
        // 首次对话（标题为空）：先用用户问题生成临时标题，随本次回复一起落库，侧边栏无需等待 AI 润色即可看到
        boolean firstRound = session.getTitle() == null || session.getTitle().isEmpty();
        String provisionalTitle = firstRound ? buildProvisionalTitle(userMessage) : null;

        UpdateWrapper<AiSession> wrapper = new UpdateWrapper<>();
        wrapper.eq("id", sessionId)
                .set("preview", buildPreview(replyToSave))
                .set("updated_at", LocalDateTime.now());
        if (firstRound) {
            wrapper.set("title", provisionalTitle);
        }
        aiSessionMapper.update(null, wrapper);

        // 再异步让 AI 润色标题，不阻塞响应线程；仅当标题仍是临时标题时才覆盖，避免冲掉手动重命名
        if (firstRound) {
            CompletableFuture.runAsync(() -> generateTitleFromFirstMessage(sessionId, userMessage, replyToSave, provisionalTitle));
        }
    }

    @Override
    public List<AiMessage> getMessagesBySessionId(Long sessionId) {
        // 校验归属：只允许读取自己的会话消息
        requireOwnedSession(sessionId);
        String key = REDIS_CHAT_PREFIX + sessionId;

        // 1. 先读 redis（每条消息是独立的元素）
        List<Object> redisMessages = redisTemplate.opsForList().range(key, 0, -1);
        if (CollUtil.isNotEmpty(redisMessages)) {
            try {
                return redisMessages.stream()
                        .map(obj -> JSON.parseObject(obj.toString(), AiMessage.class))
                        .collect(Collectors.toList());
            } catch (Exception e) {
                log.error("Redis 消息解析异常", e);
                // 解析失败就清空缓存，走数据库
                redisTemplate.delete(key);
            }
        }

        // 2. redis 没有，读数据库
        List<AiMessage> dbMessages = aiMessageMapper.selectList(
                new LambdaQueryWrapper<AiMessage>()
                        .eq(AiMessage::getSessionId, sessionId)
                        .orderByAsc(AiMessage::getCreatedAt)
        );

        // 3. 回写 redis（逐条写入，与 saveMessage 格式一致）
        if (CollUtil.isNotEmpty(dbMessages)) {
            for (AiMessage msg : dbMessages) {
                redisTemplate.opsForList().rightPush(key, msg);
            }
            redisTemplate.expire(key, REDIS_EXPIRE, TimeUnit.SECONDS);
        }

        return dbMessages;
    }

    // ===================== 私有方法 =====================

    /**
     * 获取当前登录用户 ID；未登录（含 SecurityUtils 返回的默认值 0）直接拒绝
     */
    private Long requireLoginUserId() {
        Long userId = SecurityUtils.getUserId();
        if (userId == null || userId <= 0L) {
            throw new RuntimeException("请先登录后再使用 AI 助手");
        }
        return userId;
    }

    /**
     * 校验会话存在且属于当前登录用户，否则拒绝访问
     */
    private AiSession requireOwnedSession(Long sessionId) {
        Long userId = requireLoginUserId();
        if (sessionId == null) {
            throw new RuntimeException("会话不存在或无权访问");
        }
        AiSession session = aiSessionMapper.selectOne(
                new LambdaQueryWrapper<AiSession>()
                        .eq(AiSession::getId, sessionId)
                        .eq(AiSession::getUserId, userId)
        );
        if (session == null) {
            throw new RuntimeException("会话不存在或无权访问");
        }
        return session;
    }

    private void saveMessage(Long sessionId, String role, String content) {
        AiMessage msg = new AiMessage();
        msg.setSessionId(sessionId);
        msg.setRole(role);
        msg.setContent(content);
        msg.setCreatedAt(LocalDateTime.now());
        log.info(">>> AiMessage 对象: {}", msg);
        // 先存入mysql（获取自增ID后再缓存）
        aiMessageMapper.insert(msg);
        // 再存入redis
        redisTemplate.opsForList().rightPush(REDIS_CHAT_PREFIX + sessionId, msg);
        redisTemplate.expire(REDIS_CHAT_PREFIX+sessionId,REDIS_EXPIRE, TimeUnit.SECONDS);
    }


    /**
     * 根据用户首条消息和AI回复生成会话标题
     * @param sessionId 会话ID
     * @param userMessage 用户首条消息
     * @param aiReply AI回复
     * @param expectedTitle 当前临时标题；仅当库中标题仍等于它时才更新，避免覆盖用户手动重命名
     */
    private void generateTitleFromFirstMessage(Long sessionId, String userMessage, String aiReply, String expectedTitle) {
        try {
            // 使用AI生成简短标题
            String prompt = String.format(
                "请根据以下用户问题和AI回复，生成一个简短的会话标题（不超过15个字）。\n" +
                "用户问题：%s\n" +
                "AI回复：%s\n" +
                "只需返回标题，不要其他内容。",
                truncateByCodePoints(userMessage, 100, "..."),
                truncateByCodePoints(aiReply, 100, "...")
            );

            String generatedTitle = aiChatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();

            generatedTitle = sanitizeGeneratedTitle(generatedTitle);
            if (generatedTitle.isEmpty() || generatedTitle.equals(expectedTitle)) {
                return;
            }

            int updated = aiSessionMapper.update(null, new UpdateWrapper<AiSession>()
                    .eq("id", sessionId)
                    .eq("title", expectedTitle)
                    .set("title", generatedTitle));
            if (updated > 0) {
                log.info("会话 {} 标题已生成: {}", sessionId, generatedTitle);
            }
        } catch (Exception e) {
            // 生成失败时保留临时标题，不覆盖用户可能已手动修改的标题
            log.error("生成会话标题失败，保留临时标题: sessionId={}", sessionId, e);
        }
    }

    /**
     * 用用户首条消息构造临时标题：首轮对话完成时立即落库，侧边栏马上有可读标题
     */
    private String buildProvisionalTitle(String userMessage) {
        String text = userMessage == null ? "" : userMessage
                .replaceAll("```[\\s\\S]*?```", " ")
                .replaceAll("[`*_>#~\\[\\]]", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (text.isEmpty()) {
            text = "新对话";
        }
        return truncateByCodePoints(text, TITLE_MAX_LENGTH, "...");
    }

    /**
     * 清理模型生成的标题：去代码块/换行/引号/“标题：”前缀，并按码点截断
     */
    private String sanitizeGeneratedTitle(String title) {
        if (title == null) {
            return "";
        }
        String cleaned = title
                .replaceAll("```[\\s\\S]*?```", " ")
                .replaceAll("[\\r\\n]+", " ")
                .trim();
        cleaned = cleaned.replaceFirst("^(会话)?标题[：:]\\s*", "");
        cleaned = cleaned.replaceAll("^[\\s\"'“”‘’《》]+|[\\s\"'“”‘’《》]+$", "").trim();
        return truncateByCodePoints(cleaned, TITLE_MAX_LENGTH, "...");
    }

    /**
     * 生成侧边栏预览：去掉 Markdown 符号、合并空白，按码点截断
     */
    private String buildPreview(String content) {
        if (content == null) {
            return "";
        }
        String text = content
                .replaceAll("```[\\s\\S]*?```", " [代码] ")
                .replaceAll("[`*_>#~]", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (text.isEmpty()) {
            text = content.replaceAll("\\s+", " ").trim();
        }
        return truncateByCodePoints(text, PREVIEW_MAX_LENGTH, "...");
    }

    /**
     * 按 Unicode 码点截断，避免把 emoji 等代理对劈成乱码
     */
    private String truncateByCodePoints(String text, int maxCodePoints, String suffix) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, end) + suffix;
    }
}