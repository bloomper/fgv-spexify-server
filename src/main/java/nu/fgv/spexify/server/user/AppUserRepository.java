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

package nu.fgv.spexify.server.user;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for {@link AppUser}.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByUuid(UUID uuid);

    Optional<AppUser> findBySubject(String subject);

    Optional<AppUser> findByUsername(String username);

    /**
     * Those who had the username before, for apps that still log in with it.
     */
    @Query("SELECT u FROM AppUser u JOIN u.formerUsernames f WHERE f = :username ORDER BY u.id")
    List<AppUser> findByFormerUsername(@Param("username") String username);

    Optional<AppUser> findByNavidromeUsername(String navidromeUsername);

    List<AppUser> findByNavidromeUsernameIn(Collection<String> navidromeUsernames);

    List<AppUser> findAllByOrderByLastSeenAtDesc();

    List<AppUser> findByLastSeenAtBefore(Instant before);
}
