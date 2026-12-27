package xyz.kuailemao.service;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import me.zhyd.oauth.model.AuthResponse;

import java.io.IOException;

/**
 * @author kuailemao
 * <p>
 * 创建时间：2023/12/21 17:09
 */
public interface OauthService {

    /**
     * 处理第三方登录
     *
     * @param authResponse 授权响应
     * @param request      请求
     * @param type         登录类型
     * @return 重定向参数（成功为 ?ticket=...，失败为 ?oauth_error=...）
     */
    String handleLogin(AuthResponse authResponse, HttpServletRequest request,Integer type);

    /**
     * 使用一次性登录票据换取本站登录态
     *
     * @param ticket   一次性票据
     * @param request  请求
     * @param response 响应
     */
    void loginByTicket(String ticket, HttpServletRequest request, HttpServletResponse response) throws IOException;
}
