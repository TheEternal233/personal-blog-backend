package xyz.kuailemao.service.impl;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import me.zhyd.oauth.model.AuthResponse;
import me.zhyd.oauth.model.AuthUser;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import xyz.kuailemao.constants.Const;
import xyz.kuailemao.domain.entity.LoginUser;
import xyz.kuailemao.domain.entity.User;
import xyz.kuailemao.domain.response.ResponseResult;
import xyz.kuailemao.enums.RespEnum;
import xyz.kuailemao.handler.SecurityHandler;
import xyz.kuailemao.mapper.UserMapper;
import xyz.kuailemao.service.IpService;
import xyz.kuailemao.service.OauthService;
import xyz.kuailemao.service.UserService;
import xyz.kuailemao.utils.IpUtils;
import xyz.kuailemao.utils.RedisCache;
import xyz.kuailemao.utils.WebUtil;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * @author kuailemao
 * <p>
 * 创建时间：2023/12/21 17:09
 */
@Slf4j
@Service
public class OauthServiceImpl implements OauthService {

    private static final String TICKET_PREFIX = "oauth:ticket:";
    private static final int TICKET_TTL_SECONDS = 60;

    @Resource
    private UserMapper userMapper;

    @Resource
    private UserService userService;

    @Resource
    private PasswordEncoder passwordEncoder;

    @Resource
    private IpService ipService;

    @Resource
    private RedisCache redisCache;

    @Resource
    private SecurityHandler securityHandler;

    @Override
    public String handleLogin(AuthResponse authResponse, HttpServletRequest request, Integer type) {
        if (authResponse.getCode() != 2000) {
            String msg = authResponse.getMsg() == null ? "第三方登录失败" : authResponse.getMsg();
            return buildError(msg);
        }
        AuthUser authUser = (AuthUser) authResponse.getData();
        if (authUser == null || authUser.getUuid() == null) {
            return buildError("第三方账号信息获取失败");
        }
        try {
            Long userId = Long.valueOf(authUser.getUuid());
            User existing = userMapper.selectById(userId);
            if (existing == null) {
                // 第三方账号不保存第三方 token，使用随机不可用密码，禁止密码登录
                String randomPassword = passwordEncoder.encode(UUID.randomUUID().toString());
                String ipAddr = IpUtils.getIpAddr(request);
                User user = User.builder()
                        .id(userId)
                        .username(authUser.getUsername())
                        .avatar(authUser.getAvatar())
                        .nickname(authUser.getNickname())
                        .password(randomPassword)
                        .email(authUser.getEmail())
                        .registerType(type)
                        .registerIp(ipAddr)
                        .loginType(type)
                        .loginIp(ipAddr)
                        .loginTime(new Date())
                        .build();
                if (userService.save(user)) {
                    ipService.refreshIpDetailAsyncByUidAndRegister(user.getId());
                }
            } else if (!Objects.equals(existing.getRegisterType(), type)) {
                return buildError("该账号已绑定其他登录方式");
            }
            String ticket = UUID.randomUUID().toString().replace("-", "");
            redisCache.setCacheObject(TICKET_PREFIX + ticket, userId + ":" + type, TICKET_TTL_SECONDS, TimeUnit.SECONDS);
            return "?ticket=" + ticket;
        } catch (Exception e) {
            log.error("第三方登录处理失败", e);
            return buildError("第三方登录失败，请稍后重试");
        }
    }

    @Override
    public void loginByTicket(String ticket, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (ticket == null || ticket.isBlank()) {
            renderError(response, "登录票据不能为空");
            return;
        }
        String ticketKey = TICKET_PREFIX + ticket;
        String value = redisCache.getCacheObject(ticketKey);
        // 一次性消费，防止票据被重复使用
        redisCache.deleteObject(ticketKey);
        if (value == null) {
            renderError(response, "登录票据无效或已过期，请重新登录");
            return;
        }
        try {
            String[] parts = value.split(":");
            if (parts.length != 2) {
                renderError(response, "登录票据无效，请重新登录");
                return;
            }
            Long userId = Long.valueOf(parts[0]);
            Integer type = Integer.valueOf(parts[1]);
            User user = userMapper.selectById(userId);
            if (user == null || !Objects.equals(user.getRegisterType(), type)) {
                renderError(response, "账号不存在或登录类型不匹配");
                return;
            }
            LoginUser loginUser = userService.handlerLogin(user, Const.FRONTEND_REQUEST);
            securityHandler.handlerOnAuthenticationSuccess(request, response, loginUser);
        } catch (BadCredentialsException e) {
            WebUtil.renderString(response, ResponseResult.failure(RespEnum.USERNAME_OR_PASSWORD_ERROR.getCode(), e.getMessage()).asJsonString());
        } catch (Exception e) {
            log.error("第三方登录票据兑换失败", e);
            renderError(response, "登录失败，请稍后重试");
        }
    }

    private String buildError(String message) {
        return "?oauth_error=" + URLEncoder.encode(message, StandardCharsets.UTF_8);
    }

    private void renderError(HttpServletResponse response, String message) {
        WebUtil.renderString(response, ResponseResult.failure(RespEnum.NOT_LOGIN.getCode(), message).asJsonString());
    }
}
