package xyz.kuailemao.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import me.zhyd.oauth.config.AuthConfig;
import me.zhyd.oauth.model.AuthCallback;
import me.zhyd.oauth.request.AuthGiteeRequest;
import me.zhyd.oauth.request.AuthGithubRequest;
import me.zhyd.oauth.request.AuthRequest;
import me.zhyd.oauth.utils.AuthStateUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.kuailemao.annotation.AccessLimit;
import xyz.kuailemao.domain.request.oauth.GiteeBody;
import xyz.kuailemao.domain.request.oauth.GithubBody;
import xyz.kuailemao.enums.RegisterOrLoginTypeEnum;
import xyz.kuailemao.service.OauthService;
import xyz.kuailemao.utils.RedisCache;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * @author kuailemao
 * <p>
 * 创建时间：2023/12/21 14:52
 */
@Slf4j
@Tag(name = "第三方登录")
@RestController
@RequestMapping({"/oauth", "/api/oauth"})
public class OauthController {

    @Resource
    private GiteeBody giteeBody;

    @Resource
    private GithubBody githubBody;

    @Resource
    private OauthService oauthService;

    @Resource
    private RedisCache redisCache;

    @Value("${web.index.path}")
    private String path;

    private static final String STATE_PREFIX = "oauth:state:";
    private static final int STATE_TTL_MINUTES = 10;

    // gitee登录
    @Operation(summary = "Gitee登录")
    @AccessLimit(seconds = 60, maxCount = 5)
    @GetMapping("/gitee/render")
    public void giteeRenderAuth(HttpServletResponse response) throws IOException {
        AuthRequest authRequest = getGiteeAuthRequest();
        response.sendRedirect(authRequest.authorize(createState("gitee")));
    }

    @Operation(summary = "Gitee登录回调")
    @AccessLimit(seconds = 60, maxCount = 5)
    @GetMapping("/gitee/callback")
    public void giteeLogin(AuthCallback callback, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!validateState(callback, "gitee")) {
            redirectError(response, "登录状态校验失败，请重新发起登录");
            return;
        }
        AuthRequest authRequest = getGiteeAuthRequest();
        String parameter = oauthService.handleLogin(authRequest.login(callback), request, RegisterOrLoginTypeEnum.GITEE.getRegisterType());
        response.sendRedirect(path + parameter);
    }
    // github登录
    @Operation(summary = "Github登录")
    @AccessLimit(seconds = 60, maxCount = 5)
    @GetMapping("/github/render")
    public void githubRenderAuth(HttpServletResponse response) throws IOException {
        AuthRequest authRequest = getGithubAuthRequest();
        response.sendRedirect(authRequest.authorize(createState("github")));
    }

    @Operation(summary = "Github登录回调")
    @AccessLimit(seconds = 60, maxCount = 5)
    @GetMapping("/github/callback")
    public void githubLogin(AuthCallback callback, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!validateState(callback, "github")) {
            redirectError(response, "登录状态校验失败，请重新发起登录");
            return;
        }
        AuthRequest authRequest = getGithubAuthRequest();
        String parameter = oauthService.handleLogin(authRequest.login(callback), request,RegisterOrLoginTypeEnum.GITHUB.getRegisterType());
        response.sendRedirect(path + parameter);
    }

    @Operation(summary = "第三方登录票据换取登录态")
    @AccessLimit(seconds = 60, maxCount = 10)
    @PostMapping("/ticket/login")
    public void ticketLogin(@RequestParam(value = "ticket", required = false) String ticket,
                            HttpServletRequest request,
                            HttpServletResponse response) throws IOException {
        oauthService.loginByTicket(ticket, request, response);
    }

    /**
     * 生成一次性 state 并保存到 Redis，回调时比对
     */
    private String createState(String type) {
        String state = AuthStateUtils.createState();
        redisCache.setCacheObject(STATE_PREFIX + state, type, STATE_TTL_MINUTES, TimeUnit.MINUTES);
        return state;
    }

    /**
     * 校验并消费 state，防止登录 CSRF
     */
    private boolean validateState(AuthCallback callback, String type) {
        if (callback == null || callback.getState() == null || callback.getState().isBlank()) {
            return false;
        }
        String stateKey = STATE_PREFIX + callback.getState();
        String savedType = redisCache.getCacheObject(stateKey);
        redisCache.deleteObject(stateKey);
        return type.equals(savedType);
    }

    private void redirectError(HttpServletResponse response, String message) throws IOException {
        response.sendRedirect(path + "?oauth_error=" + URLEncoder.encode(message, StandardCharsets.UTF_8));
    }

    /**
     * 获取gitee授权请求
     * @return gitee授权请求
     */
    private AuthRequest getGiteeAuthRequest() {
        return new AuthGiteeRequest(AuthConfig.builder()
                .clientId(giteeBody.getClientId())
                .clientSecret(giteeBody.getClientSecret())
                .redirectUri(giteeBody.getRedirectUri())
                .build());
    }

    /**
     * 获取github授权请求
     * @return github授权请求
     */
    private AuthRequest getGithubAuthRequest() {
        return new AuthGithubRequest(AuthConfig.builder()
                .clientId(githubBody.getClientId())
                .clientSecret(githubBody.getClientSecret())
                .redirectUri(githubBody.getRedirectUri())
                .build());
    }


}