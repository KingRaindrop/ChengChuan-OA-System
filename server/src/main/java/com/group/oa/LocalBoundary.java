package com.group.oa;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;

@Component
public class LocalBoundary extends OncePerRequestFilter {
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
        if (host == null || !host.matches("(?i)(localhost|127[.]0[.]0[.]1)(:[0-9]{1,5})?")
                || (origin != null && !origin.equalsIgnoreCase("http://" + host))
                || "cross-site".equals(req.getHeader("Sec-Fetch-Site"))) {
            res.setStatus(403);
            return;
        }
        if ("POST".equals(req.getMethod()) && (req.getContentLengthLong() < 0 || req.getContentLengthLong() > 65536)) {
            res.setStatus(413);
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
