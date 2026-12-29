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

import nu.fgv.spexify.server.TestClock;
import nu.fgv.spexify.server.navidrome.NavidromeClient;
import nu.fgv.spexify.server.user.AppUser;
import nu.fgv.spexify.server.user.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Users not seen for 36 months are deleted, here and in Navidrome.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class RetentionServiceTest {

    private final TestClock clock = new TestClock(Instant.parse("2029-11-01T10:00:00Z"));
    @Mock
    private AppUserRepository userRepository;
    @Mock
    private NavidromeClient navidrome;

    private static AppUser user(final String username) {
        final AppUser user = new AppUser();

        user.setUsername(username + "@spexify.test");
        user.setNavidromeUsername(username);
        return user;
    }

    @Test
    void deletesUsersNotSeenFor36MonthsFromNavidromeFirst() throws IOException {
        final AppUser lisa = user("lisa");

        when(userRepository.findByLastSeenAtBefore(Instant.parse("2026-11-01T10:00:00Z"))).thenReturn(List.of(lisa));

        new RetentionService(userRepository, navidrome, clock).run();

        verify(navidrome).deleteUser("lisa");
        verify(userRepository).delete(lisa);
    }

    @Test
    void keepsAUserNavidromeCouldNotDeleteAndReportsTheFailure() throws IOException {
        final AppUser lisa = user("lisa");
        final AppUser olle = user("olle");

        when(userRepository.findByLastSeenAtBefore(Instant.parse("2026-11-01T10:00:00Z"))).thenReturn(List.of(lisa, olle));
        doThrow(new IOException("down")).when(navidrome).deleteUser("lisa");

        assertThatThrownBy(() -> new RetentionService(userRepository, navidrome, clock).run()).isInstanceOf(IllegalStateException.class);
        verify(userRepository, never()).delete(lisa);
        verify(userRepository).delete(olle);
    }
}
