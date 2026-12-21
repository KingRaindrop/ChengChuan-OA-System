package com.group.oa;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Container fallback. Never serialize the servlet's error attributes, URL or exception. */
@Controller
public class PilotErrorController implements ErrorController {
    private final FailureRecorder recorder;

    public PilotErrorController(FailureRecorder recorder) {
        this.recorder = recorder;
    }

    @RequestMapping("${spring.web.error.path:${error.path:/error}}")
    ResponseEntity<?> error(HttpServletRequest request, HttpServletResponse output) {
        int status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer s
            && s >= 400 && s <= 599 ? s : 404;
        String code = codeFor(status);
        String id = request.getAttribute("rid") instanceof String value
            && value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
            ? value : UUID.randomUUID().toString();
        request.setAttribute("rid", id);
        // The original filter may already have set both headers before the error dispatch.
        output.setHeader("X-Request-Id", id);
        output.setHeader("Cache-Control", "no-store");
        recorder.record(request, id, status, code);
        var response = ResponseEntity.status(status);
        if (wantsJson(request)) {
            return response.contentType(MediaType.APPLICATION_JSON).body(Map.of("requestId", id, "code", code));
        }
        return response.contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
            .body(PAGE.formatted(status, status, status, id));
    }

    private static boolean wantsJson(HttpServletRequest request) {
        String path = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String value
            ? value : request.getRequestURI();
        if ("/api".equals(path) || path.startsWith("/api/")) return true;
        String accept = request.getHeader("Accept");
        String type = request.getContentType();
        return (accept != null && accept.toLowerCase(Locale.ROOT).contains("json"))
            || (type != null && type.toLowerCase(Locale.ROOT).contains("json"));
    }

    static String codeFor(int status) {
        return switch (status) {
            case 401 -> "SESSION_EXPIRED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 408 -> "REQUEST_TIMEOUT";
            case 409 -> "CONFLICT";
            case 413 -> "PAYLOAD_TOO_LARGE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            case 429 -> "RATE_LIMITED";
            case 502 -> "BAD_GATEWAY";
            case 503 -> "UNAVAILABLE";
            case 504 -> "GATEWAY_TIMEOUT";
            default -> status >= 500 ? "INTERNAL_ERROR" : "INVALID_INPUT";
        };
    }

    // Keep a usable GET link and selectable ID even if the application bundle cannot load.
    private static final String PAGE = """
        <!doctype html>
        <html lang="zh-CN"><head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <meta name="color-scheme" content="light dark">
          <title>HTTP %d · 澄川办公</title>
          <script src="/appearance-init.js"></script>
          <link rel="icon" href="/brand.svg" type="image/svg+xml">
          <link rel="stylesheet" href="/tokens.css">
          <link rel="stylesheet" href="/status-page.css">
          <script src="/status-page.js" defer></script>
        </head>
        <body>
          <main data-status="%d">
            <header>
              <div><img width="30" height="30" src="/brand.svg" alt=""><strong id="brand">澄川办公</strong></div>
              <select hidden id="language" aria-label="Language">
                <option value="zh-CN">简体中文</option>
                <option value="zh-TW">繁體中文（台灣）</option>
                <option value="zh-HK">繁體中文（香港）</option>
                <option value="en-US">English</option>
              </select>
            </header>
            <section aria-labelledby="headline">
              <div class="status">
                <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor"
                     stroke-width="2" stroke-linecap="round" aria-hidden="true">
                  <circle cx="12" cy="12" r="9"/><path d="M12 7v6m0 4h.01"/>
                </svg>
                HTTP %d
              </div>
              <h1 id="headline">暂时无法打开页面</h1>
              <p id="guidance">请返回工作台核对结果。如需帮助，请向 IT 服务台提供请求编号。</p>
              <div class="diagnostic">
                <span id="identifier">请求编号</span>
                <code tabindex="0" id="request-id">%s</code>
                <button hidden id="copy-id" type="button">复制编号</button>
              </div>
              <p role="status" id="feedback"></p>
              <a id="back-home" href="/">返回工作台</a>
            </section>
          </main>
        </body></html>
        """;
}
