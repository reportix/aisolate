package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.ConversationsFormDTO;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Counts;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Place;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.conversation.ConversationProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * What must go of conversations goes, at the start and then every six hours: every conversation of
 * an airlock that keeps none, whether it never did, was switched off or no longer exists; and each
 * conversation of an airlock that keeps them whose last exchange is older than its days in force,
 * the airlock's or else the install's, never more than the cap. Each goes with its exchanges; the
 * audit trail is not touched. A line says how many went, never whose or which, and another how many
 * removals failed, by their exceptions' classes.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ConversationRetention {

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final ConversationRepository conversations;
  private final ConversationProperties properties;

  /**
   * One at a time in this backend, as {@link #dropAll}: two that remove the same rows in two orders
   * could deadlock.
   */
  @Scheduled(
      initialDelay = 0,
      fixedDelayString = "${aisolate.conversations.retention-interval:PT6H}")
  public synchronized void run() {
    Instant now = Instant.now();
    Map<Place, Integer> keeping = new LinkedHashMap<>();
    for (Space space : spaces.list()) {
      for (Airlock airlock : airlocks.list(space.id())) {
        ConversationsFormDTO setting = airlock.conversations();
        if (setting.keep()) {
          keeping.put(
              new Place(airlock.spaceId(), airlock.id()),
              properties.retentionInForce(setting.retentionDays()));
        }
      }
    }
    List<Counts> removed = new ArrayList<>();
    Map<String, Integer> failed = new TreeMap<>();
    // First, while the read is fresh: an airlock switched on since the read loses what it stored
    // meanwhile. Each removal is a statement of its own, and one that fails, a deadlock or a time
    // out, stops none of the others: the airlocks after it would wait six more hours.
    remove(() -> conversations.deleteOutside(keeping.keySet()), removed, failed);
    keeping.forEach((place, days) ->
        remove(
            () -> conversations.deleteIdle(place.space(), place.airlock(), cutoff(now, days)),
            removed,
            failed));
    int conversationCount = removed.stream().mapToInt(Counts::conversations).sum();
    int exchangeCount = removed.stream().mapToInt(Counts::exchanges).sum();
    if (conversationCount > 0 || exchangeCount > 0) {
      log.info(
          "conversation retention: removed {} conversations and {} exchanges",
          conversationCount,
          exchangeCount);
    }
    if (!failed.isEmpty()) {
      log.warn(
          "conversation retention: {} of {} removals failed, tried again at the next run: {}",
          failed.values().stream().mapToInt(Integer::intValue).sum(),
          keeping.size() + 1,
          failed.entrySet().stream()
              .map(byClass -> byClass.getKey() + " (" + byClass.getValue() + ")")
              .collect(Collectors.joining(", ")));
    }
  }

  /**
   * One removal: its counts, or its failure counted by its exception's class alone. Never the
   * message: PostgreSQL's quotes the rows it met, whose person and conversation id among them.
   */
  private static void remove(
      Supplier<Counts> removal, List<Counts> removed, Map<String, Integer> failed) {
    try {
      removed.add(removal.get());
    } catch (RuntimeException failure) {
      failed.merge(failure.getClass().getSimpleName(), 1, Integer::sum);
    }
  }

  /** The install's clean slate ({@code DELETE /v1/spaces}): every conversation, of everyone. */
  public synchronized Counts dropAll() {
    Counts removed = conversations.deleteAll();
    log.info(
        "conversation retention: the reset removed {} conversations and {} exchanges",
        removed.conversations(),
        removed.exchanges());
    return removed;
  }

  /**
   * That many days before now, and never before 1970, which no conversation predates: days in force
   * of millions, an install's way to say "for ever", would ask PostgreSQL for a time before 4713
   * BC, which it refuses.
   */
  private static Instant cutoff(Instant now, int days) {
    Instant cutoff = now.minus(Duration.ofDays(days));
    return cutoff.isBefore(Instant.EPOCH) ? Instant.EPOCH : cutoff;
  }
}
