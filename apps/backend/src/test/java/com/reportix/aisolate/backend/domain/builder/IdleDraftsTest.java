package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionOperations;

class IdleDraftsTest {

  // The schedule calls run: a run that fails is logged and the next one tries again, whatever
  // the scheduler would do with what it threw.
  @Test
  void givenAStopThatFails_whenTheScheduleRunsIt_thenNothingIsThrownAndNothingSynced() {
    // Arrange: the database is away
    AirlockVersionRepository versions = mock(AirlockVersionRepository.class);
    when(versions.stopIdle(any()))
        .thenThrow(new DataAccessResourceFailureException("database away"));
    ClusterSyncService clusterSync = mock(ClusterSyncService.class);
    IdleDrafts idleDrafts =
        new IdleDrafts(
            versions,
            mock(VersionEvents.class),
            mock(LendingRecord.class),
            clusterSync,
            new BuilderProperties(3, 20, 7, 8000),
            TransactionOperations.withoutTransaction(),
            Clock.systemUTC());

    // Act / Assert
    assertThatCode(idleDrafts::run).doesNotThrowAnyException();
    verify(versions).stopIdle(any());
    verifyNoInteractions(clusterSync);
  }
}
