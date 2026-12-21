package com.group.oa;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.Collections;
import java.util.UUID;

@Component
public class LocalBoundary extends OncePerRequestFilter {
    private final FailureRecorder failures;
    public LocalBoundary(FailureRecorder failures) { this.failures = failures; }

    private void deny(HttpServletResponse res, String rid, int status) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"requestId\":\"" + rid + "\",\"code\":\"" + PilotErrorController.codeFor(status) + "\"}");
    }
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String rid = UUID.randomUUID().toString();
        req.setAttribute("rid", rid);
        res.setHeader("X-Request-Id", rid);
        res.setHeader("Referrer-Policy","no-referrer");
        res.setHeader("X-Content-Type-Options","nosniff");
        res.setHeader("Content-Security-Policy", "default-src 'self'; object-src 'none'; connect-src 'self'; frame-ancestors 'none'; style-src 'self' 'unsafe-inline'; base-uri 'none'; form-action 'self'");
        res.setHeader("Cache-Control", "no-store");
        String host = req.getHeader("Host");
        String origin = req.getHeader("Origin");
        boolean forwarded = Collections.list(req.getHeaderNames()).stream().anyMatch(name ->
            name.equalsIgnoreCase("Forwarded") || name.equalsIgnoreCase("X-Real-IP")
            || name.regionMatches(true,0,"X-Forwarded-",0,12));
        if (!"127.0.0.1".equals(req.getRemoteAddr()) || forwarded ||
                host == null || !host.matches("(?i)(localhost|127[.]0[.]0[.]1)(:[0-9]{1,5})?")
                || (origin != null && !origin.equalsIgnoreCase("http://" + host))
                || "cross-site".equals(req.getHeader("Sec-Fetch-Site"))) {
            // Reject before looking up a session or opening a database connection.
            logger.warn("boundary_rejected id=" + rid + " status=403");
            deny(res,rid,403);
            return;
        }
        if ("POST".equals(req.getMethod()) && (req.getContentLengthLong() < 0 || req.getContentLengthLong() > 65536)) {
            failures.record(req,rid,413,"PAYLOAD_TOO_LARGE");
            deny(res,rid,413);
            return;
        }
        // Only Vite content-addressed resources may be immutable. Keep /api and HTML private.
        if (("GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod())) &&
                req.getRequestURI().matches("/assets/[A-Za-z0-9_-]+-[A-Za-z0-9_-]{8,}[.](css|js|woff2|svg)")) {
            res.setHeader("Cache-Control","public, max-age=31536000, immutable");
        } else if ("/appearance-init.js".equals(req.getRequestURI())) {
            res.setHeader("Cache-Control","no-cache");
        }
        chain.doFilter(req, res);
    }
}
