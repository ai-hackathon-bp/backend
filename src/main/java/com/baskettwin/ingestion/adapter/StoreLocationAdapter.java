package com.baskettwin.ingestion.adapter;

public interface StoreLocationAdapter extends SourceAdapter {
  int discover(double latitude, double longitude, double radiusKm);
}
