package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.infrastructure.audit.AuditIngestPort;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.config.AuditIngestToken;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Where a version's pods get its code at start: the artifact by its digest, for the version's code
 * token alone (docs/configuration.md, "The code"). No user calls it, so it has no AIsolate UI role;
 * served on the ingest port alone ({@link AuditIngestPort}). The pod checks the digest of what it
 * got.
 *
 * <p>A version built in the AIsolate UI has no code of its own. Its pods ask under its own name,
 * with its own token, and are served the code the version it follows holds now, for that code's
 * digest alone and only while the built version runs ({@link Effective}).
 */
@RestController
@RequiredArgsConstructor
public class CodeController {

  private static final String BEARER = "Bearer ";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final AirlockVersionRepository versions;
  private final AuditProperties properties;

  // Written to the response itself: an async body would end at the container's async timeout.
  @GetMapping(AuditIngestPort.CODE_PATH + "/{space}/{airlock}/{version}/{digest}")
  public void fetch(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @PathVariable String space,
      @PathVariable String airlock,
      @PathVariable String version,
      @PathVariable String digest,
      HttpServletResponse response)
      throws IOException {
    String token =
        authorization != null && authorization.startsWith(BEARER)
            ? authorization.substring(BEARER.length()).strip()
            : null;
    if (token == null || token.isBlank()) {
      refuse(response, HttpStatus.UNAUTHORIZED, "a code token is required");
      return;
    }
    if (!AuditIngestToken.matchesCode(properties.ingestKey(), token, space, airlock, version)) {
      refuse(response, HttpStatus.FORBIDDEN, "forbidden");
      return;
    }
    Optional<AirlockVersionRepository.Row> row =
        versions.find(airlock, version).filter(found -> found.spaceId().equals(space));
    // The token was the asking version's own; the code is that of what it runs. A built version
    // that runs nothing has none, and a digest its followed version held before is other code.
    var code =
        row.flatMap(found -> Effective.of(found, name -> versions.find(airlock, name).orElse(null)))
            .map(Effective::jar)
            .filter(Objects::nonNull)
            .filter(jar -> jar.digest().equalsIgnoreCase(digest));
    if (code.isEmpty()) {
      refuse(response, HttpStatus.NOT_FOUND, "no such code: the version holds other code or none");
      return;
    }
    AirlockVersionRepository.Built built = row.get().built();
    response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
    response.setContentLengthLong(code.get().size());
    versions.streamCode(
        airlock, built == null ? version : built.from(), response.getOutputStream());
  }

  private static void refuse(HttpServletResponse response, HttpStatus status, String detail)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response
        .getWriter()
        .write(JSON.writeValueAsString(ProblemDetail.forStatusAndDetail(status, detail)));
  }
}
