package com.baskettwin.ai.mock;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockReceiptExtractionProvider implements ReceiptExtractionProvider {
  public ReceiptExtraction extract(ExtractionInput in) {
    boolean fixture = in.fixture() != null && in.fixture().matches("pepsi-[123]");
    if (!fixture)
      return new ReceiptExtraction(
          "",
          null,
          Instant.now(),
          "HUF",
          BigDecimal.ZERO,
          List.of(),
          Metadata.mock(
              "MockReceiptExtractionProvider",
              0,
              "This image was not interpreted. Enter the receipt lines and confirm them"
                  + " manually."));
    var line =
        new ReceiptLine(
            "PEPSI MAX 1,5L",
            "Pepsi Max 1.5 L",
            2L,
            BigDecimal.ONE,
            new BigDecimal("599"),
            new BigDecimal("599"),
            "5990000000002",
            .98);
    return new ReceiptExtraction(
        "ALDI · synthetic demo",
        2L,
        Instant.now().minusSeconds(Long.parseLong(in.fixture().substring(6)) * 86400),
        "HUF",
        new BigDecimal("599"),
        List.of(line),
        Metadata.mock(
            "MockReceiptExtractionProvider",
            .98,
            "Synthetic demo receipt. No image interpretation. Total excludes returnable-container"
                + " deposit in this simplified receipt fixture."));
  }
}
