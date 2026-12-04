package com.reportix.aisolate.airlock.infrastructure.conversation;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Where the conversation of an admitted exchange is kept (C6). An airlock that keeps none: nowhere,
 * an empty conversation and nothing recorded. One that keeps them: at the backend when the pod was
 * given its conversation endpoints, else in the pod's own memory, which a restart empties. A
 * person's history is the backend's alone.
 */
@Component
public class ConversationsFactory {

  /** Null: the pod's own memory. */
  private final BackendConversations backend;

  /**
   * One memory per airlock: a pod in a cluster serves one, but one run by hand serves every airlock
   * of its documents, and a person's {@code default} conversation of one is not another's.
   */
  private final Map<String, InProcessConversations> inProcess = new ConcurrentHashMap<>();

  @Autowired
  public ConversationsFactory(AirlockProperties properties, MeterRegistry meters) {
    this(
        properties.conversations().url(),
        properties.audit().tokenFile(),
        meters,
        BackendConversations.Waits.DEFAULT);
  }

  /**
   * @param url the backend's conversation endpoints; blank: the pod's own memory
   * @param tokenFile the version's ingest token, which authorises both of the backend's calls
   * @throws IllegalStateException a URL without the token file: the pod does not start
   */
  public ConversationsFactory(
      String url, String tokenFile, MeterRegistry meters, BackendConversations.Waits waits) {
    if (url == null || url.isBlank()) {
      backend = null;
      return;
    }
    if (tokenFile == null || tokenFile.isBlank()) {
      throw new IllegalStateException(
          "AISOLATE_CONVERSATIONS_URL is set but AISOLATE_AUDIT_TOKEN_FILE is not: the version's"
              + " ingest token authorises the conversation's calls");
    }
    backend = new BackendConversations(URI.create(url.strip()), Path.of(tokenFile), meters, waits);
  }

  /**
   * The backend's conversation client, which a person's history is asked through; empty without
   * {@code AISOLATE_CONVERSATIONS_URL}, where the pod's own memory serves no history (decision 13).
   */
  public Optional<BackendConversations> backend() {
    return Optional.ofNullable(backend);
  }

  /** C6: none, the pod's own memory, or the backend. */
  public OpenConversation openFor(AirlockDefinition airlock, Jwt jwt, String requested) {
    if (!airlock.keepsConversations()) {
      return OpenConversation.none(requested);
    }
    if (backend != null) {
      return backend.open(airlock, jwt, requested);
    }
    return inProcess
        .computeIfAbsent(
            airlock.spaceId() + "/" + airlock.id(), served -> new InProcessConversations())
        .open(jwt.getSubject(), requested);
  }
}
