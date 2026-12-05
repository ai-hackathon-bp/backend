package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
class RecommendationMigrationTest {
  @Container static MariaDBContainer<?> maria = new MariaDBContainer<>("mariadb:11.4");

  @Test
  void upgradeFromV18ReclassifiesFoodButPreservesUnrelatedRequests() throws Exception {
    Flyway.configure()
        .dataSource(maria.getJdbcUrl(), maria.getUsername(), maria.getPassword())
        .target("18")
        .load()
        .migrate();
    try (var connection =
            DriverManager.getConnection(
                maria.getJdbcUrl(), maria.getUsername(), maria.getPassword());
        var s = connection.createStatement()) {
      s.executeUpdate(
          "INSERT INTO product_categories(id,name) VALUES('other','Other'),('cheese','Cheese')");
      s.executeUpdate(
          "INSERT INTO users(id,email,password_hash,display_name)"
              + " VALUES(1,'migration@example.invalid','test','Fixture')");
      s.executeUpdate("INSERT INTO shopping_lists(id,user_id,title) VALUES(1,1,'Migration')");
      var expected =
          Map.of(
              "keménysajt",
              "cheese",
              "felvágott",
              "cold-cuts",
              "szaloncukor",
              "candy",
              "sonkás pizza",
              "other",
              "sonkás szendvics",
              "other",
              "szaloncukor akasztó",
              "other");
      try (var insert =
          connection.prepareStatement(
              "INSERT INTO"
                  + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,resolved_twin_version)"
                  + " VALUES(1,?,?,'other',1,'PIECE',3)")) {
        for (var name : expected.keySet()) {
          insert.setString(1, name);
          insert.setString(2, name);
          insert.executeUpdate();
        }
      }
      Flyway.configure()
          .dataSource(maria.getJdbcUrl(), maria.getUsername(), maria.getPassword())
          .load()
          .migrate();
      try (var rows =
          s.executeQuery(
              "SELECT raw_text,category_id,resolved_twin_version FROM shopping_list_items")) {
        int count = 0;
        while (rows.next()) {
          String name = rows.getString(1), category = rows.getString(2);
          count++;
          assertEquals(expected.get(name), category, name);
          if (category.equals("other")) assertEquals(3L, rows.getLong(3));
          else assertNull(rows.getObject(3));
        }
        assertEquals(expected.size(), count);
      }
    }
  }
}
