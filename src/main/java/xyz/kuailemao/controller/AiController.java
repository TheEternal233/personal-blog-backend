package xyz.kuailemao.controller;

import com.alibaba.fastjson.JSON;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Disposable;
import xyz.kuailemao.domain.entity.AiMessage;
import xyz.kuailemao.domain.entity.AiSession;
import xyz.kuailemao.domain.response.Result;
import xyz.kuailemao.service.AiService;
import xyz.kuailemao.utils.SecurityUtils;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;


@Slf4j
@RestController
@RequestMapping("/api/ai")
public class AiController {

    @Resource
    private AiService aiService;

    // 创建新会话
    @PostMapping("/sessions")
    public Result createSession(@RequestBody AiSession session) {
        return Result.success(aiService.createSession(session));
    }

    // 获取会话列表
    @GetMapping("/sessions")
    public Result getSessions() {
        return Result.success(aiService.getSessionList());
    }

    // 获取会话详情
    @GetMapping("/sessions/{id}")
    public Result getSession(@PathVariable Long id) {
        return Result.success(aiService.getSessionById(id));
    }

    // 更新会话标题
    @PutMapping("/sessions/{id}")
    public Result updateSessionTitle(@PathVariable Long id, @RequestBody AiSession session) {
        aiService.updateSessionTitle(id, session.getTitle());
        return Result.success();
    }

    // 删除会话
    @DeleteMapping("/sessions/{id}")
    public Result deleteSession(@PathVariable Long id) {
        aiService.deleteSession(id);
        return Result.success();
    }

    // 发送消息（AI 回复 + 记忆 + 函数调用）
    @PostMapping("/chat")
    public Result sendMessage(@RequestBody AiMessage message) {
        log.info("接收到的对象: {}", message);
        log.info("sessionId: {}, content: {}", message.getSessionId(), message.getContent());
        String reply = aiService.chatWithMemory(message.getSessionId(), message.getContent());
        return Result.success(reply);
    }

    // 流式发送消息（SSE：token 增量推送，结束后保存完整回复）
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody AiMessage message) {
        Long sessionId = message.getSessionId();
        String content = message.getContent();
        if (sessionId == null || !StringUtils.hasText(content)) {
            throw new RuntimeException("sessionId 或 消息内容不能为空");
        }

        // 用户 id 必须在请求线程上解析：流式回调线程没有 SecurityContext
        Long userId = SecurityUtils.getUserId();
        // 校验会话归属（不存在则自动创建）
        AiSession session = aiService.ensureSessionForChat(sessionId, userId);
        if (session == null) {
            throw new RuntimeException("会话创建失败");
        }
        // 先落库用户消息，再开始流式生成
        aiService.saveUserMessage(sessionId, content);

        SseEmitter emitter = new SseEmitter(180_000L);
        StringBuilder acc = new StringBuilder();
        AtomicBoolean finished = new AtomicBoolean(false);
        // holder 用于在 send 失败（客户端断开）时取消上游订阅
        final Disposable[] holder = new Disposable[1];
        log.info("SSE 流式对话开始: sessionId={}, userId={}", sessionId, userId);

        holder[0] = aiService.streamAiReply(sessionId, content).subscribe(
                token -> {
                    if (!StringUtils.hasText(token)) {
                        return;
                    }
                    acc.append(token);
                    if (!sendSse(emitter, finished, "token", token)) {
                        // 客户端已断开，取消上游，避免浪费 token
                        Disposable d = holder[0];
                        if (d != null) {
                            d.dispose();
                        }
                    }
                },
                err -> {
                    log.error("SSE 流式对话异常: sessionId={}", sessionId, err);
                    // 已生成一半的回复也要落库，保证上下文完整
                    if (acc.length() > 0) {
                        try {
                            aiService.completeAiReply(sessionId, content, acc.toString());
                        } catch (Exception ex) {
                            log.error("保存部分 AI 回复失败: sessionId={}", sessionId, ex);
                        }
                    }
                    sendSse(emitter, finished, "error", err.getMessage() == null ? "AI 回复异常" : err.getMessage());
                    completeQuietly(emitter, finished);
                },
                () -> {
                    try {
                        aiService.completeAiReply(sessionId, content, acc.toString());
                    } catch (Exception ex) {
                        log.error("保存 AI 回复失败: sessionId={}", sessionId, ex);
                    }
                    sendSse(emitter, finished, "done", "ok");
                    completeQuietly(emitter, finished);
                }
        );

        emitter.onCompletion(() -> {
            finished.set(true);
            Disposable d = holder[0];
            if (d != null) {
                d.dispose();
            }
        });
        emitter.onTimeout(() -> {
            finished.set(true);
            Disposable d = holder[0];
            if (d != null) {
                d.dispose();
            }
        });
        emitter.onError(t -> {
            finished.set(true);
            Disposable d = holder[0];
            if (d != null) {
                d.dispose();
            }
        });
        return emitter;
    }

    /**
     * 发送一条 SSE 事件（JSON 编码，避免 token 中的换行破坏事件帧）
     * @return true 发送成功；false 发送失败（客户端断开）
     */
    private boolean sendSse(SseEmitter emitter, AtomicBoolean finished, String type, String content) {
        if (finished.get()) {
            return false;
        }
        try {
            Map<String, String> payload = new HashMap<>();
            payload.put("type", type);
            payload.put("content", content == null ? "" : content);
            emitter.send(SseEmitter.event().data(JSON.toJSONString(payload)));
            return true;
        } catch (IOException | IllegalStateException e) {
            finished.set(true);
            return false;
        }
    }

    private void completeQuietly(SseEmitter emitter, AtomicBoolean finished) {
        if (finished.compareAndSet(false, true)) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        }
    }

    // 获取会话消息历史
    @GetMapping("/sessions/{id}/messages")
    public Result getSessionMessages(@PathVariable Long id) {
        List<AiMessage> messages = aiService.getMessagesBySessionId(id);
        return Result.success(messages);
    }
}