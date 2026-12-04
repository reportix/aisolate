package com.reportix.aisolate.airlock.domain.airlock;

import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;

/**
 * A request admission let through: the airlock version it asked, and the key its exchange's audit
 * line is sealed with, taken at admission so that the line is sealed and kept whatever happens to
 * the key cache or the backend while the exchange runs.
 *
 * @param sealingKey null on a pod that does not seal (no ingest, or a development install's), and
 *     on one that does when the key could not be had and the pod does not fail closed: the line is
 *     then dropped and counted
 */
public record Admitted(AirlockDefinition airlock, SealingKey sealingKey) {}
