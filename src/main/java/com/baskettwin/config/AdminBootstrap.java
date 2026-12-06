package com.baskettwin.config;

import com.baskettwin.common.SearchDefaults;

import com.baskettwin.common.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AdminBootstrap implements ApplicationRunner {
  private final Db db;
  private final PasswordEncoder passwords;
  private final String email, password;

  public AdminBootstrap(
      Db db,
      PasswordEncoder passwords,
      @Value("${ADMIN_EMAIL:}") String email,
      @Value("${ADMIN_PASSWORD:}") String password) {
    this.db = db;
    this.passwords = passwords;
    this.email = email;
    this.password = password;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    if (email.isBlank() || password.isBlank()) return;
    Db.require(password.length() >= 12, "Admin password must have at least 12 characters");
    if (!db.rows("SELECT id FROM users WHERE email=?", email.toLowerCase(java.util.Locale.ROOT))
        .isEmpty()) return;
    long u =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name,role) VALUES(?,?,'Team"
                + " admin','ADMIN')",
            email.toLowerCase(java.util.Locale.ROOT),
            passwords.encode(password));
    db.update("INSERT INTO user_settings(user_id) VALUES(?)", u);
    db.update(
        "INSERT INTO user_locations(user_id,label,latitude,longitude)"
            + " VALUES(?,'Budapest',?,?)",
        u, SearchDefaults.LATITUDE, SearchDefaults.LONGITUDE);
    db.update("INSERT INTO digital_twins(user_id) VALUES(?)", u);
  }
}
