package com.conlangs.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Notes slow API requests in the admin log. */
@Component
public class RequestLogFilter extends OncePerRequestFilter {
    private static final long SLOW_MS = 1500;
    private final AppLog applog;
    private final DebugLog debug;

    public RequestLogFilter(AppLog applog, DebugLog debug) {
        this.applog = applog;
        this.debug = debug;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        long t0 = System.currentTimeMillis();
        String uri = req.getRequestURI();
        boolean watch = uri.contains("/api/") && !uri.startsWith("/rune/api/admin/log") && !uri.startsWith("/rune/api/admin/debug") && debug.on();
        if (watch) Db.startStats();
        try {
            chain.doFilter(req, res);
        } finally {
            long ms = System.currentTimeMillis() - t0;
            if (watch) {
                long[] db = Db.endStats();
                String q = req.getQueryString() == null ? "" : "?" + req.getQueryString();
                debug.log("perf", AppLog.uid(req.getSession(false)), req.getMethod() + " " + uri + (q.length() > 120 ? q.substring(0, 120) + "..." : q), res.getStatus(),
                        ms + " ms; " + db[0] + " queries, " + db[1] + " ms in the database; heap " + DebugLog.heap(), null);
            }
            if (ms >= SLOW_MS && req.getRequestURI().contains("/api/") && !req.getRequestURI().startsWith("/rune/api/admin/log")) {
                applog.warn("system", AppLog.uid(req.getSession(false)), req.getMethod() + " " + req.getRequestURI(), res.getStatus(), "Slow request: " + ms + " ms");
            }
        }
    }
}
