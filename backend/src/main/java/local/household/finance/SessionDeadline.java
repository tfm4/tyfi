package local.household.finance;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Clock;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Background status/data reads cannot keep an unattended household unlocked. */
final class SessionDeadline extends OncePerRequestFilter {
  static final String ATTRIBUTE = "householdSessionDeadline";
  private final Clock clock;

  SessionDeadline() {
    this(Clock.systemUTC());
  }

  SessionDeadline(Clock clock) {
    this.clock = clock;
  }

  static void started(HttpServletRequest request, HttpServletResponse response) {
    long now = System.currentTimeMillis();
    HttpSession session = request.getSession();
    long deadline = now + session.getMaxInactiveInterval() * 1000L;
    session.setAttribute(ATTRIBUTE, deadline);
    headers(response, now, deadline);
  }

  private static void headers(HttpServletResponse response, long now, long deadline) {
    response.setHeader("X-Tyfi-Session-Expires-At", Long.toString(deadline));
    response.setHeader("X-Tyfi-Server-Time", Long.toString(now));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    String path = request.getServletPath();
    if (path.equals("/api/login")) {
      chain.doFilter(request, response);
      return;
    }
    if (authentication != null
        && authentication.getPrincipal() instanceof SecurityConfig.HouseholdUser
        && path.startsWith("/api/")) {
      HttpSession session = request.getSession(false);
      if (session == null) {
        response.setStatus(401);
        return;
      }
      long now = clock.millis();
      boolean expired;
      synchronized (session) {
        Object stored = session.getAttribute(ATTRIBUTE);
        long deadline =
            stored instanceof Long value ? value : now + session.getMaxInactiveInterval() * 1000L;
        expired = now >= deadline;
        if (expired) {
          session.invalidate();
          SecurityContextHolder.clearContext();
        } else {
          boolean background =
              "true".equals(request.getHeader("X-Tyfi-Background"))
                  || path.equals("/api/session");
          if (!background) deadline = now + session.getMaxInactiveInterval() * 1000L;
          session.setAttribute(ATTRIBUTE, deadline);
          headers(response, now, deadline);
        }
      }
      if (expired && !path.equals("/api/csrf")) {
        response.setStatus(401);
        return;
      }
    }
    chain.doFilter(request, response);
  }
}
