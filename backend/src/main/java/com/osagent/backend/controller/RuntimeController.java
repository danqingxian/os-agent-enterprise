package com.osagent.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.security.SecurityUtil;
import com.osagent.backend.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Browser JWT terminates here. Only the server identity and verified user claims go upstream. */
@RestController
@RequestMapping("/runtime")
public class RuntimeController {
    private static final String ID = "[A-Za-z0-9_-][A-Za-z0-9_.:-]{0,127}";
    private static final Map<String, Pattern> ROUTES = Map.of(
        "GET", Pattern.compile("/catalog|/runs(?:/" + ID + "(?:/events|/report)?)?"),
        "POST", Pattern.compile("/runs|/runs/" + ID + "/(?:cancel|decision)|/servers/" + ID
            + "/(?:enable|disable|refresh)|/workflows"),
        "DELETE", Pattern.compile("/workflows/" + ID));
    private static final int MAX_BODY = 1024 * 1024;
    private final String baseUrl;
    private final String serviceToken;
    private final ObjectMapper json;

    public RuntimeController(@Value("${AGENT_RUNTIME_URL:http://127.0.0.1:19100}") String baseUrl,
                             @Value("${AGENT_RUNTIME_TOKEN:}") String serviceToken, ObjectMapper json) {
        URI uri = URI.create(baseUrl.trim());
        if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("AGENT_RUNTIME_URL 必须是固定的 HTTP 服务地址");
        }
        this.baseUrl = uri.toASCIIString().replaceFirst("/+$", "") + "/v2";
        this.serviceToken = serviceToken.trim();
        this.json = json;
    }

    @RequestMapping("/**")
    public void proxy(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String prefix = request.getContextPath() + "/runtime";
        String uri = request.getRequestURI();
        String path = uri.startsWith(prefix) ? uri.substring(prefix.length()) : "";
        String method = request.getMethod();
        Pattern allowed = ROUTES.get(method);
        if (allowed == null || !allowed.matcher(path).matches()) {
            error(response, 404, "运行时接口不存在");
            return;
        }
        if (!SecurityUtil.isAuthenticated()) {
            error(response, 401, "请先登录");
            return;
        }
        if (serviceToken.isBlank()) {
            error(response, 503, "尚未配置运行时服务令牌");
            return;
        }

        UserPrincipal user = SecurityUtil.user();
        String permissions = user.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .filter(p -> !p.startsWith("ROLE_") && p.matches("[A-Za-z0-9_.:-]+"))
            .distinct().sorted().collect(Collectors.joining(","));
        boolean events = path.matches("/runs/" + ID + "/events");
        boolean report = path.matches("/runs/" + ID + "/report");
        String query = "";
        if (events) {
            String after = request.getParameter("after");
            if (after != null && !after.matches("[0-9]{1,18}")) {
                error(response, 400, "事件序号必须为非负整数");
                return;
            }
            query = "?after=" + (after == null ? "0" : after);
        }
        byte[] body = method.equals("POST") ? request.getInputStream().readNBytes(MAX_BODY + 1) : new byte[0];
        if (body.length > MAX_BODY) {
            error(response, 413, "请求内容过大");
            return;
        }

        // Never forward the incoming Authorization, cookies, query string or X-Aegis-* headers.
        HttpURLConnection upstream = (HttpURLConnection) URI.create(baseUrl + path + query).toURL().openConnection();
        try {
            upstream.setInstanceFollowRedirects(false);
            upstream.setConnectTimeout(3000);
            upstream.setReadTimeout(events ? 90_000 : 60_000);
            upstream.setRequestMethod(method);
            upstream.setRequestProperty("Authorization", "Bearer " + serviceToken);
            upstream.setRequestProperty("X-Aegis-User", user.id().toString());
            upstream.setRequestProperty("X-Aegis-Permissions", permissions);
            upstream.setRequestProperty("Accept", events ? "text/event-stream" : report ? "text/markdown" : "application/json");
            if (method.equals("POST")) {
                upstream.setRequestProperty("Content-Type", "application/json");
                upstream.setDoOutput(true);
                upstream.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = upstream.getOutputStream()) {
                    out.write(body);
                }
            }
            int status = upstream.getResponseCode();
            // The runtime authenticates this service. Only Spring may expire a browser session.
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
                error(response, 502, "巡检运行时服务身份校验失败，请检查服务令牌配置");
                return;
            }
            if (status < 200 || (status >= 300 && status < 400)) {
                error(response, 502, "运行时返回了意外响应");
                return;
            }
            boolean failed = status >= 400;
            try (InputStream input = failed ? upstream.getErrorStream() : upstream.getInputStream()) {
                if (failed && (input == null || upstream.getContentType() == null
                        || !upstream.getContentType().startsWith("application/json"))) {
                    error(response, status, "运行时请求失败");
                    return;
                }
                response.setStatus(status);
                response.setHeader("Cache-Control", "no-store");
                if (status == 204) return;
                if (!failed && events) {
                    response.setContentType("text/event-stream;charset=UTF-8");
                    response.setHeader("X-Accel-Buffering", "no");
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
                    byte[] buffer = new byte[8192];
                    int count;
                    while (System.nanoTime() < deadline && (count = input.read(buffer)) >= 0) {
                        response.getOutputStream().write(buffer, 0, count);
                        response.flushBuffer();
                    }
                } else {
                    response.setContentType(!failed && report ? "text/markdown;charset=UTF-8" : "application/json");
                    input.transferTo(response.getOutputStream());
                }
            }
        } catch (SocketTimeoutException e) {
            error(response, 504, "运行时响应超时");
        } catch (IOException e) {
            error(response, 502, "无法连接运行时服务");
        } finally {
            upstream.disconnect();
        }
    }

    private void error(HttpServletResponse response, int status, String detail) throws IOException {
        if (response.isCommitted()) return;
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType("application/json");
        json.writeValue(response.getOutputStream(), Map.of("detail", detail));
    }
}
