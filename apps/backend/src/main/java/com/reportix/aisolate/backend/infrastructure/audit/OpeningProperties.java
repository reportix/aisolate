package com.reportix.aisolate.backend.infrastructure.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The settings of the openings of a person's audit text ({@code aisolate.audit.openings.*}, the
 * chart's {@code platform.audit.openings.*}). {@link OpeningConfig} refuses at start what is none.
 *
 * @param approvals 2: an approver other than the requester decides; 1: a request is approved as it
 *     is made
 * @param maxDays the most days a request's period holds, its first and its last day both counted
 * @param hours how long an approved opening stays open, from its approval
 * @param lapseDays how long a request waits for a decision before it lapses
 */
@ConfigurationProperties("aisolate.audit.openings")
public record OpeningProperties(
    @DefaultValue("2") int approvals,
    @DefaultValue("31") int maxDays,
    @DefaultValue("8") int hours,
    @DefaultValue("7") int lapseDays) {}
