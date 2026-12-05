package com.baskettwin.ingestion.live;

import java.util.List;
import org.springframework.context.annotation.*;

@Configuration
public class RetailSources {
  private final RetailHttp http;
  private final RetailParser parser;
  private final LiveCatalog catalog;
  private final LiveSettings config;

  public RetailSources(RetailHttp h, RetailParser p, LiveCatalog c, LiveSettings s) {
    http = h;
    parser = p;
    catalog = c;
    config = s;
  }

  private RetailPageAdapter create(String id, String scope, String... urls) {
    return new RetailPageAdapter(id, scope, List.of(urls), http, parser, catalog, config);
  }

  @Bean
  RetailPageAdapter lidl() {
    return create("lidl", "PROMOTION_REGION", "https://www.lidl.hu/");
  }

  @Bean
  RetailPageAdapter penny() {
    return create("penny", "PROMOTION_REGION", "https://www.penny.hu/");
  }

  @Bean
  RetailPageAdapter auchan() {
    return create(
        "auchan",
        "ONLINE_STORE",
        "https://auchan.hu/shop/auchan-kedvenc-uht-tej-01-percent-1-l.p-993824",
        "https://auchan.hu/shop/friss-elelmiszer/tejtermek-tojas-sajt/tejek-tejitalok-novenyi-italok/tartos-uht-tej.c-6541");
  }

  @Bean
  RetailPageAdapter coop() {
    return create(
        "coop-online",
        "ONLINE_STORE",
        "https://www.cooponline.hu/TOLLE-UHT-TEJ-1-5-1L",
        "https://www.cooponline.hu/Tej");
  }

  @Bean
  RetailPageAdapter groby() {
    return create("groby", "ONLINE_STORE", "https://www.groby.hu/");
  }

  @Bean
  RetailPageAdapter spar() {
    return create("spar", "DOCUMENT_DISCOVERY", "https://www.spar.hu/");
  }
}
