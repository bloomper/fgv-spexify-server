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

import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexify.server.navidrome.NavidromeClient;
import nu.fgv.spexify.server.user.AppUser;
import nu.fgv.spexify.server.user.AppUserRepository;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Deletes the users not seen for 36 months (product spec 7): in the web or through an app. Their app passwords, API
 * keys and copied ratings, likes and plays go with them, and so does their user in Navidrome, with their stars,
 * playlists and play counts. A user Navidrome cannot delete now is kept and tried again on the next run.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Service
public class RetentionService {

    static final int USER_MONTHS = 36;

    private final AppUserRepository userRepository;
    private final NavidromeClient navidrome;
    private final Clock clock;

    public RetentionService(final AppUserRepository userRepository, final NavidromeClient navidrome, final Clock clock) {
        this.userRepository = userRepository;
        this.navidrome = navidrome;
        this.clock = clock;
    }

    public void run() {
        final Instant before = clock.instant().atOffset(ZoneOffset.UTC).minusMonths(USER_MONTHS).toInstant();
        final List<AppUser> users = userRepository.findByLastSeenAtBefore(before);
        int failed = 0;

        for (final AppUser user : users) {
            try {
                navidrome.deleteUser(user.getNavidromeUsername());
                userRepository.delete(user);
            } catch (final IOException e) {
                log.warn("Could not delete {} from Navidrome; kept until the next run", user.getUuid(), e);
                failed++;
            }
        }
        log.info("Deleted {} users not seen for {} months", users.size() - failed, USER_MONTHS);
        if (failed > 0) {
            throw new IllegalStateException(failed + " users could not be deleted from Navidrome");
        }
    }
}
