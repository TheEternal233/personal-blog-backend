package xyz.kuailemao.service.impl;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import xyz.kuailemao.constants.RedisConst;
import xyz.kuailemao.service.PublicService;
import xyz.kuailemao.utils.RedisCache;

import java.util.Date;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * @author kuailemao
 * <p>
 * 创建时间：2023/10/16 17:06
 */
@Slf4j
@Service
public class PublicServiceImpl implements PublicService {

    private static final String SEND_LIMIT_PREFIX = "verifyCode:sendLimit:";
    private static final int SEND_INTERVAL_SECONDS = 60;

    @Resource
    private RedisCache redisCache;

    @Resource
    private RabbitTemplate rabbitTemplate;

    @Value("${spring.rabbitmq.routingKey.email}")
    private String routingKey;

    @Value("${spring.rabbitmq.exchange.email}")
    private String exchange;

    /**
     * 发送邮箱验证码
     *
     * @param type  邮箱类型
     * @param email 邮箱地址
     * @return 提示信息
     */
    @Override
    public String registerEmailVerifyCode(String type, String email) {
        // 加锁，防止同一时间被同一人调用多次
        synchronized (email.intern()) {
            // 同一邮箱 60 秒内只允许发送一次，防止验证码轰炸
            String sendLimitKey = SEND_LIMIT_PREFIX + type + RedisConst.SEPARATOR + email;
            if (Boolean.TRUE.equals(redisCache.isHasKey(sendLimitKey))) {
                return "验证码发送过于频繁，请稍后再试";
            }
            // 生成验证码
            String verifyCode = String.valueOf((int) ((Math.random() * 9 + 1) * 100000));
            // 保存到redis，设置过期时间为5分钟
            redisCache.setCacheObject(RedisConst.VERIFY_CODE + type + RedisConst.SEPARATOR + email, verifyCode, RedisConst.VERIFY_CODE_EXPIRATION, TimeUnit.MINUTES);
            redisCache.setCacheObject(sendLimitKey, "1", SEND_INTERVAL_SECONDS, TimeUnit.SECONDS);
            // 发送邮件
            Map<String, Object> senEmail = Map.of("email", email, "code", verifyCode, "type", type);
            try {
                rabbitTemplate.convertAndSend(exchange, routingKey, senEmail);
            } catch (Exception ex) {
                log.warn("RabbitMQ 不可用，跳过异步消息: {}", ex.getMessage());
            }

            return "验证码已发送，请注意查收！";
        }
    }

    /**
     * 发送邮箱通知
     *
     * @param type  邮箱类型
     * @param email 邮箱地址
     */
    @Override
    public void sendEmail(String type, String email, Map<String, Object> content) {
        // 发送邮件
        try {
            if (content != null) {
                content.put("email", email);
                content.put("type", type);
                rabbitTemplate.convertAndSend(exchange, routingKey, content);
            } else rabbitTemplate.convertAndSend(exchange, routingKey, Map.of("email", email, "type", type));
        } catch (Exception ex) {
            log.warn("RabbitMQ 不可用，跳过异步消息: {}", ex.getMessage());
        }

        log.info("邮件通知消息发送完毕，发送时间为：{}，发送的消息类型：{}，发送的邮箱：{}", new Date(), type, email);
    }
}
