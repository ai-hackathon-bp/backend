package com.baskettwin.security;

import org.springframework.security.core.context.SecurityContextHolder;

public final class CurrentUser {
  private CurrentUser() {}

  public static long id() {
    return Long.parseLong(SecurityContextHolder.getContext().getAuthentication().getName());
  }
}
