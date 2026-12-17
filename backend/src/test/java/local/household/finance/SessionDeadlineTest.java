package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class SessionDeadlineTest {
  static final long NOW = Instant.parse("2026-11-21T12:00:00Z").toEpochMilli();
  final SessionDeadline filter =
      new SessionDeadline(Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));

  @BeforeEach
  void authenticate() {
    var user = new SecurityConfig.HouseholdUser("fixture", "not-a-production-password", 1);
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  MockHttpServletRequest request(String path, long deadline) {
    var request = new MockHttpServletRequest();
    request.setServletPath(path);
    var session = new MockHttpSession();
    session.setMaxInactiveInterval(1800);
    session.setAttribute(SessionDeadline.ATTRIBUTE, deadline);
    request.setSession(session);
    return request;
  }

  @Test
  void backgroundReadsAdvertiseDeadlineWithoutExtendingIt() throws Exception {
    var request = request("/api/dashboard", NOW + 45000);
    request.addHeader("X-Tyfi-Background", "true");
    var response = new MockHttpServletResponse();
    var chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertEquals(Long.toString(NOW + 45000), response.getHeader("X-Tyfi-Session-Expires-At"));
    assertEquals(NOW + 45000, request.getSession().getAttribute(SessionDeadline.ATTRIBUTE));
    assertNotNull(chain.getRequest());
  }

  @Test
  void activityRenewsOnlyAnUnexpiredSession() throws Exception {
    var request = request("/api/session/extend", NOW + 1000);
    request.setMethod("POST");
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertEquals(Long.toString(NOW + 1800000), response.getHeader("X-Tyfi-Session-Expires-At"));
    assertEquals(NOW + 1800000, request.getSession().getAttribute(SessionDeadline.ATTRIBUTE));
  }

  @Test
  void expiredBackgroundRequestIsRejectedDespiteContainerSessionStillExisting() throws Exception {
    var request = request("/api/accounts", NOW);
    request.addHeader("X-Tyfi-Background", "true");
    var session = (MockHttpSession) request.getSession();
    var response = new MockHttpServletResponse();
    var chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertEquals(401, response.getStatus());
    assertTrue(session.isInvalid());
    assertNull(chain.getRequest());
    assertNull(SecurityContextHolder.getContext().getAuthentication());
  }

  @Test
  void expiredSessionCannotBeExtendedAndFreshLoginCsrfIsStillAvailable() throws Exception {
    var request = request("/api/session/extend", NOW - 1);
    request.setMethod("POST");
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertEquals(401, response.getStatus());
    authenticate();
    var csrf = request("/api/csrf", NOW - 1);
    var chain = new MockFilterChain();
    filter.doFilter(csrf, new MockHttpServletResponse(), chain);
    assertNotNull(chain.getRequest());
    assertNull(SecurityContextHolder.getContext().getAuthentication());
  }

  @Test
  void sessionStatusDoesNotRenewDeadline() throws Exception {
    var request = request("/api/session", NOW + 1000);
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertEquals(Long.toString(NOW + 1000), response.getHeader("X-Tyfi-Session-Expires-At"));
  }
}
