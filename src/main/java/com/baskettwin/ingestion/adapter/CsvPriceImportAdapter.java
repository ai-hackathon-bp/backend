package com.baskettwin.ingestion.adapter;

import com.baskettwin.ingestion.PriceImportService;
import java.io.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.stereotype.Component;

@Component
public class CsvPriceImportAdapter implements PriceSourceAdapter {
  private final PriceImportService imports;

  public CsvPriceImportAdapter(PriceImportService imports) {
    this.imports = imports;
  }

  public String id() {
    return "csv";
  }

  public String scope() {
    return "PHYSICAL_STORE";
  }

  public Set<String> capabilities() {
    return Set.of("VALIDATED_IMPORT", "ROW_ERRORS");
  }

  public boolean enabled() {
    return true;
  }

  public int sync() {
    throw new IllegalArgumentException("Upload an authorized CSV file to import");
  }

  public PriceImportService.ImportResult parse(byte[] bytes) {
    try (var reader =
            new InputStreamReader(
                new ByteArrayInputStream(bytes), java.nio.charset.StandardCharsets.UTF_8);
        var parser =
            CSVFormat.DEFAULT
                .builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .setTrim(true)
                .get()
                .parse(reader)) {
      var rows = new ArrayList<Map<String, String>>();
      for (var r : parser) {
        rows.add(r.toMap());
        if (rows.size() > 10000) throw new IllegalArgumentException("Maximum 10000 rows");
      }
      return imports.importRows(id(), rows);
    } catch (IOException e) {
      throw new IllegalArgumentException("Invalid CSV document");
    }
  }
}
