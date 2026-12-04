package com.reportix.aisolate.backend.infrastructure.audit;

import com.reportix.aisolate.config.AuditText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Says at start, once, that a development install keeps its audit text in clear: the setting is one
 * word in the chart's values, and an install made from a development install's values would
 * otherwise store every person's text without anyone reading of it. Nothing is said in a sealing
 * install.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AuditTextWarning {

  private final AuditProperties properties;

  @EventListener(ApplicationReadyEvent.class)
  void warnIfClear() {
    if (properties.textMode() == AuditText.CLEAR) {
      log.warn(
          "this install does not seal audit text (AISOLATE_AUDIT_TEXT=clear): every question,"
              + " answer and tool argument is stored in clear; for development only");
    }
  }
}
