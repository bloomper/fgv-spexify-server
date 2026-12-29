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

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import nu.fgv.spexify.server.util.Uuids;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Someone who has used Spexify, copied from their login: the Keycloak subject, the username they type into Subsonic
 * apps and their display name. The username is their address and may change; {@link #navidromeUsername}, by which
 * Navidrome knows them, never does, so what they have there stays theirs.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Entity
@DynamicUpdate
@Table(name = "app_user")
@Getter
@Setter
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "uuid", nullable = false, updatable = false, length = 36)
    private UUID uuid = Uuids.v7();

    @Column(name = "subject", nullable = false, updatable = false)
    private String subject;

    /**
     * Null when someone else's account has it now and this one has not logged in with its new one yet.
     */
    @Column(name = "username")
    private @Nullable String username;

    /**
     * The name Navidrome knows the user by, never shown to anyone. A new user's is their uuid, which no one had before.
     */
    @Column(name = "navidrome_username", nullable = false, updatable = false)
    private String navidromeUsername = uuid.toString();

    /**
     * Usernames the user had before, which their apps may still log in with.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "app_user_former_username", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "username", nullable = false)
    @Fetch(FetchMode.SUBSELECT)
    private Set<String> formerUsernames = new HashSet<>();

    @Column(name = "display_name")
    private @Nullable String displayName;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    /**
     * Gives the user a new username, or none when it is someone else's now; their apps may go on using the old one.
     */
    public void changeUsername(final @Nullable String changed) {
        final String former = username;

        username = changed;
        if (former != null && !former.equalsIgnoreCase(changed) && formerUsernames.stream().noneMatch(former::equalsIgnoreCase)) {
            formerUsernames.add(former);
        }
        if (changed != null) {
            formerUsernames.removeIf(changed::equalsIgnoreCase);
        }
    }

    /**
     * The username, or one they had while the new one is not known.
     */
    public String shownUsername() {
        return username != null ? username : formerUsernames.stream().sorted().findFirst().orElse("");
    }

    /**
     * Every username the user's apps may log in with.
     */
    public Set<String> loginUsernames() {
        final Set<String> all = new HashSet<>(formerUsernames);

        if (username != null) {
            all.add(username);
        }
        return all;
    }
}
