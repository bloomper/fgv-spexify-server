/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nu.fgv.spexify.server.maintenance;

import nu.fgv.spexify.server.user.Caller;
import nu.fgv.spexify.server.user.CallerService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Anders Jacobsson
 * @since 1.0
 */
class MaintenanceServiceTest {

    private static MaintenanceService service(final MockEnvironment environment) {
        final CallerService callerService = mock(CallerService.class);

        when(callerService.current()).thenReturn(mock(Caller.class));
        return new MaintenanceService(new MaintenanceJobs(Map.of()), callerService, environment, Runnable::run);
    }

    @Test
    void readsTheSchedulesFromTheProperties() {
        final MockEnvironment environment = new MockEnvironment()
                .withProperty(MaintenanceJob.SPEX_REFRESH.cronProperty(), " 0 15 3 * * * ")
                .withProperty(MaintenanceJob.UPLOAD_CLEANUP.cronProperty(), "-")
                .withProperty(MaintenanceJob.LOUDNESS_SCAN.cronProperty(), "0 45 3 * * *")
                .withProperty(MaintenanceJob.LISTENING_SYNC.cronProperty(), "0 15 4 * * *")
                .withProperty(MaintenanceJob.SCORE_ALIGN.cronProperty(), "0 30 4 * * *")
                .withProperty(MaintenanceJob.RETENTION.cronProperty(), "0 45 4 * * *");

        assertThat(service(environment).statuses())
                .extracting(MaintenanceService.MaintenanceJobStatus::job, MaintenanceService.MaintenanceJobStatus::schedule)
                .containsExactly(
                        tuple(MaintenanceJob.SPEX_REFRESH, "0 15 3 * * *"),
                        tuple(MaintenanceJob.UPLOAD_CLEANUP, null),
                        tuple(MaintenanceJob.LOUDNESS_SCAN, "0 45 3 * * *"),
                        tuple(MaintenanceJob.LISTENING_SYNC, "0 15 4 * * *"),
                        tuple(MaintenanceJob.SCORE_ALIGN, "0 30 4 * * *"),
                        tuple(MaintenanceJob.RETENTION, "0 45 4 * * *"));
    }
}
