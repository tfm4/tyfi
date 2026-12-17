package local.household.finance;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfig {
  @Bean
  BCryptPasswordEncoder encoder() {
    return new BCryptPasswordEncoder(12);
  }

  @Bean
  ApplicationRunner bootstrap(
      JdbcTemplate db,
      BCryptPasswordEncoder encoder,
      @Value("${finance.username}") String username,
      @Value("${finance.password}") String password) {
    return args -> {
      if (db.queryForObject("select count(*) from household", Integer.class) == 0) {
        if (password.trim().length() < 14)
          throw new IllegalStateException(
              "Initial household password needs at least 14 characters");
        db.update(
            "insert into household(id,username,password_hash) values(1,?,?) on conflict do nothing",
            username,
            encoder.encode(password.trim()));
      }
    };
  }

  @Bean
  UserDetailsService users(JdbcTemplate db) {
    return username ->
        db
            .query(
                "select username,password_hash,credential_version from household where username=?",
                (rs, i) -> new HouseholdUser(rs.getString(1), rs.getString(2), rs.getLong(3)),
                username)
            .stream()
            .findFirst()
            .orElseThrow(() -> new UsernameNotFoundException("Invalid login"));
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http, JdbcTemplate db) throws Exception {
    http.authorizeHttpRequests(
            a ->
                a.dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(
                        org.springframework.http.HttpMethod.GET,
                        "/",
                        "/index.html",
                        "/assets/**",
                        "/favicon.ico",
                        "/health")
                    .permitAll()
                    .requestMatchers("/api/csrf", "/api/login", "/actuator/health")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .formLogin(
            f ->
                f.loginProcessingUrl("/api/login")
                    .successHandler(
                        (r, s, a) -> {
                          HouseholdUser user = (HouseholdUser) a.getPrincipal();
                          Long current =
                              db.queryForObject(
                                  "select credential_version from household where id=1",
                                  Long.class);
                          if (current == null || current != user.epoch) {
                            r.getSession().invalidate();
                            org.springframework.security.core.context.SecurityContextHolder
                                .clearContext();
                            s.setStatus(401);
                            return;
                          }
                          r.getSession().setAttribute("householdCredentialVersion", user.epoch);
                          SessionDeadline.started(r, s);
                          s.setStatus(204);
                        })
                    .failureHandler((r, s, e) -> s.setStatus(401)))
        .logout(l -> l.logoutUrl("/api/logout").logoutSuccessHandler((r, s, a) -> s.setStatus(204)))
        .exceptionHandling(e -> e.authenticationEntryPoint((r, s, x) -> s.sendError(401)))
        .headers(
            h ->
                h.contentSecurityPolicy(
                    c ->
                        c.policyDirectives(
                            "default-src 'self'; script-src 'self'; style-src 'self'"
                                + " 'unsafe-inline'; img-src 'self' data:; connect-src 'self';"
                                + " font-src 'self'; object-src 'none'; base-uri 'self';"
                                + " frame-ancestors 'none'; form-action 'self'")))
        .addFilterBefore(new LoginThrottle(), UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(new CredentialEpochFilter(db), UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(new SessionDeadline(), UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  static class HouseholdUser extends User {
    final long epoch;

    HouseholdUser(String username, String password, long epoch) {
      super(
          username,
          password,
          java.util.List.of(
              new org.springframework.security.core.authority.SimpleGrantedAuthority(
                  "ROLE_HOUSEHOLD")));
      this.epoch = epoch;
    }
  }

  static class CredentialEpochFilter extends OncePerRequestFilter {
    private final JdbcTemplate db;

    CredentialEpochFilter(JdbcTemplate db) {
      this.db = db;
    }

    protected void doFilterInternal(
        HttpServletRequest req, HttpServletResponse res, FilterChain chain)
        throws ServletException, IOException {
      var authentication =
          org.springframework.security.core.context.SecurityContextHolder.getContext()
              .getAuthentication();
      HttpSession session = req.getSession(false);
      if (authentication != null && authentication.getPrincipal() instanceof HouseholdUser) {
        Object epoch = session == null ? null : session.getAttribute("householdCredentialVersion");
        Long current =
            db.queryForObject("select credential_version from household where id=1", Long.class);
        if (!(epoch instanceof Long) || !epoch.equals(current)) {
          if (session != null) session.invalidate();
          org.springframework.security.core.context.SecurityContextHolder.clearContext();
          res.setStatus(401);
          return;
        }
      }
      chain.doFilter(req, res);
    }
  }

  static class LoginThrottle extends OncePerRequestFilter {
    private final ArrayDeque<Instant> attempts = new ArrayDeque<>();

    protected void doFilterInternal(
        HttpServletRequest req, HttpServletResponse res, FilterChain chain)
        throws ServletException, IOException {
      if (req.getMethod().equals("POST") && req.getServletPath().equals("/api/login")) {
        synchronized (attempts) {
          Instant cutoff = Instant.now().minusSeconds(300);
          while (!attempts.isEmpty() && attempts.peek().isBefore(cutoff)) attempts.remove();
          if (attempts.size() >= 10) {
            res.setHeader("Retry-After", "300");
            res.setStatus(429);
            return;
          }
          attempts.add(Instant.now());
        }
      }
      chain.doFilter(req, res);
    }
  }
}
