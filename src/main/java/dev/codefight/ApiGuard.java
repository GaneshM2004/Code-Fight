package dev.codefight;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
class ApiGuard extends OncePerRequestFilter {
    private final String origin;
    private final RateLimiter limiter;
    private final WorkerKey worker;

    ApiGuard(@Value("${arena.origin}") String origin, RateLimiter limiter, WorkerKey worker) {
        this.origin = origin;
        this.limiter = limiter;
        this.worker = worker;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        if (req.getRequestURI().equals("/actuator/health") && req.getMethod().equals("GET")) {
            chain.doFilter(req, res);
            return;
        }
        if (req.getRequestURI().startsWith("/internal/judge/")) {
            if (!req.getMethod().equals("POST") || req.getHeader("Origin") != null
                    || !worker.valid(req.getHeader("Authorization"))) {
                res.sendError(403);
                return;
            }
            if (req.getContentLengthLong() < 0 || req.getContentLengthLong() > 400000) {
                res.sendError(413);
                return;
            }
            req.setAttribute("workerAuthenticated", true);
            chain.doFilter(req,res);
            return;
        }
        boolean write = !req.getMethod().equals("GET") && !req.getMethod().equals("HEAD");
        if (write && (!origin.equals(req.getHeader("Origin")) || !"1".equals(req.getHeader("X-Code-Fight")))) {
            res.sendError(403);
            return;
        }
        int max = (req.getRequestURI().endsWith("/submissions") || req.getRequestURI().endsWith("/runs")
                || req.getRequestURI().endsWith("/edit")
                || req.getRequestURI().endsWith("/replay")) ? 400000 : 2048;
        if (req.getContentLengthLong() > max || req.getHeader("Transfer-Encoding") != null) {
            res.sendError(413);
            return;
        }
        try {
            if (!limiter.allow("ip:" + req.getRemoteAddr(), 240, 10)) {
                res.setHeader("Retry-After", "1");
                res.sendError(429);
                return;
            }
        } catch (DataAccessException unavailable) {
            res.sendError(503);
            return;
        }
        chain.doFilter(req, res);
    }
}
