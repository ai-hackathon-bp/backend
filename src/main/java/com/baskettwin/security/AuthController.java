package com.baskettwin.security;

import com.baskettwin.common.SearchDefaults;

import com.baskettwin.common.Db;
import com.baskettwin.config.DemoData;
import com.baskettwin.user.UserRepository;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final Db db;
  private final UserRepository users;
  private final PasswordEncoder passwords;
  private final SecurityContextRepository contexts;
  private final DemoData demo;
  private final boolean demoEnabled;

  @Value("${app.live.catalog:false}")
  private boolean liveCatalog;

  @Value("${app.live.dev-tools:false}")
  private boolean devTools;

  @Value("${app.ai-provider:mock}")
  private String aiProvider;

  @Value("${server.servlet.session.cookie.secure:true}")
  private boolean secureCookie;

  private String hash(String token) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private void guestCookie(HttpServletResponse response, String token, long seconds) {
    response.addHeader(
        "Set-Cookie",
        org.springframework.http.ResponseCookie.from("BT_GUEST", token)
            .httpOnly(true)
            .secure(secureCookie)
            .sameSite("Lax")
            .path("/api/v1/auth")
            .maxAge(seconds)
            .build()
            .toString());
  }

  @PostMapping("/guest")
  @Transactional
  public Map<String, Object> guest(HttpServletRequest r, HttpServletResponse s) {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && !"anonymousUser".equals(auth.getName())) return me();
    if (r.getCookies() != null)
      for (var cookie : r.getCookies()) {
        if (!cookie.getName().equals("BT_GUEST") || cookie.getValue().length() > 128) continue;
        var found =
            db.rows(
                "SELECT g.user_id FROM guest_sessions g JOIN users u ON u.id=g.user_id WHERE"
                    + " token_hash=? AND expires_at>CURRENT_TIMESTAMP AND u.guest=true",
                hash(cookie.getValue()));
        if (!found.isEmpty()) return signIn(Db.id(found.getFirst(), "userId"), "USER", r, s);
      }
    long id =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name,demo,guest) VALUES(?,?,?,?,true)",
            "guest-" + UUID.randomUUID() + "@example.invalid",
            passwords.encode(UUID.randomUUID().toString()),
            "Shopper",
            demoEnabled);
    initialize(id);
    byte[] bytes = new byte[32];
    new java.security.SecureRandom().nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.update(
        "INSERT INTO guest_sessions(token_hash,user_id,expires_at) VALUES(?,?,?)",
        hash(token),
        id,
        java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(15552000)));
    guestCookie(s, token, 15552000);
    return signIn(id, "USER", r, s);
  }

  public AuthController(
      Db db,
      UserRepository users,
      PasswordEncoder passwords,
      SecurityContextRepository contexts,
      DemoData demo,
      @Value("${app.demo}") boolean enabled) {
    this.db = db;
    this.users = users;
    this.passwords = passwords;
    this.contexts = contexts;
    this.demo = demo;
    this.demoEnabled = enabled;
  }

  public record Credentials(
      @Email @NotBlank String email,
      @Size(min = 10, max = 72) String password,
      @Size(max = 80) String displayName) {}

  @GetMapping("/csrf")
  public Map<String, String> csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

  @GetMapping("/config")
  public Map<String, Object> config() {
    return Map.of(
        "demoEnabled",
        demoEnabled,
        "aiProvider",
        aiProvider,
        "catalogMode",
        liveCatalog ? "live" : "demo",
        "devTools",
        devTools);
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  public Map<String, Object> register(
      @Valid @RequestBody Credentials c, HttpServletRequest r, HttpServletResponse s) {
    Db.require(c.password() != null, "Password is required");
    String email = c.email().toLowerCase(Locale.ROOT).trim();
    Db.require(users.findByEmail(email).isEmpty(), "Email is already registered");
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && !"anonymousUser".equals(auth.getName())) {
      long current = CurrentUser.id();
      if (Db.bool(db.one("SELECT guest FROM users WHERE id=?", current), "guest")) {
        db.update(
            "UPDATE users SET email=?,password_hash=?,display_name=?,guest=false WHERE id=?",
            email,
            passwords.encode(c.password()),
            c.displayName() == null ? "Shopper" : c.displayName(),
            current);
        db.update("DELETE FROM guest_sessions WHERE user_id=?", current);
        guestCookie(s, "", 0);
        return signIn(current, "USER", r, s);
      }
    }
    long id =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name) VALUES(?,?,?)",
            email,
            passwords.encode(c.password()),
            c.displayName() == null || c.displayName().isBlank() ? "Shopper" : c.displayName());
    initialize(id);
    return signIn(id, "USER", r, s);
  }

  @PostMapping("/login")
  public Map<String, Object> login(
      @Valid @RequestBody Credentials c, HttpServletRequest r, HttpServletResponse s) {
    var user =
        users
            .findByEmail(c.email().toLowerCase(Locale.ROOT).trim())
            .orElseThrow(
                () ->
                    new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Incorrect email or password"));
    if (c.password() == null || !passwords.matches(c.password(), user.passwordHash))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Incorrect email or password");
    return signIn(user.id, user.role, r, s);
  }

  @PostMapping("/demo")
  @Transactional
  public Map<String, Object> demo(HttpServletRequest r, HttpServletResponse s) {
    if (!demoEnabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    long id =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name,demo) VALUES(?,?,?,true)",
            "demo-" + UUID.randomUUID() + "@example.invalid",
            passwords.encode(UUID.randomUUID().toString()),
            "Demo shopper");
    initialize(id);
    demo.history(id);
    return signIn(id, "USER", r, s);
  }

  private void initialize(long id) {
    db.update("INSERT INTO user_settings(user_id) VALUES(?)", id);
    db.update(
        "INSERT INTO user_locations(user_id,label,latitude,longitude) VALUES(?,'Budapest',?,?)",
        id, SearchDefaults.LATITUDE, SearchDefaults.LONGITUDE);
    db.update("INSERT INTO digital_twins(user_id) VALUES(?)", id);
  }

  private Map<String, Object> signIn(
      long id, String role, HttpServletRequest r, HttpServletResponse s) {
    r.getSession(true);
    r.changeSessionId();
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        new UsernamePasswordAuthenticationToken(
            Long.toString(id), null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, r, s);
    return db.one("SELECT id,email,display_name,role,demo,guest FROM users WHERE id=?", id);
  }

  @GetMapping("/me")
  public Map<String, Object> me() {
    try {
      return db.one(
          "SELECT id,email,display_name,role,demo,guest FROM users WHERE id=?", CurrentUser.id());
    } catch (NumberFormatException e) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in");
    }
  }

  @PostMapping("/logout")
  public Map<String, String> logout(HttpServletRequest r, HttpServletResponse s) {
    if (r.getCookies() != null)
      for (var cookie : r.getCookies())
        if (cookie.getName().equals("BT_GUEST"))
          db.update("DELETE FROM guest_sessions WHERE token_hash=?", hash(cookie.getValue()));
    guestCookie(s, "", 0);
    var session = r.getSession(false);
    if (session != null) session.invalidate();
    SecurityContextHolder.clearContext();
    return Map.of("status", "SIGNED_OUT");
  }
}
