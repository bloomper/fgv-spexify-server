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

import nu.fgv.spexify.server.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who the caller is, from the access token, and how they are recorded.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class CallerServiceTest {

    private final TestClock clock = new TestClock(Instant.parse("2026-11-01T10:00:00Z"));
    @Mock
    private AppUserRepository repository;
    @Mock
    private PlatformTransactionManager transactionManager;
    private CallerService service;

    private static Jwt jwt(final String subject, final String username) {
        final Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "none").claim("azp", "fgv-spexify")
                .claim("preferred_username", username).claim("name", "Lisa Lyssnare");

        return (subject == null ? builder : builder.subject(subject)).build();
    }

    @BeforeEach
    void setUp() {
        service = new CallerService(repository, clock, transactionManager);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void rolesComeFromTheClientsAuthoritiesOnly() {
        final Caller caller = CallerService.fromJwt(jwt("s-1", "lisa@spexify.test"),
                List.of("ROLE_fgv-spexify_USER", "ROLE_fgv-spexify_EDITOR", "ROLE_fgv-spexify_UNKNOWN", "ROLE_fgv-spexregister_ADMIN"));

        assertThat(caller.roles()).containsExactlyInAnyOrder(Role.USER, Role.EDITOR);
        assertThat(caller.username()).isEqualTo("lisa@spexify.test");
        assertThat(caller.displayName()).isEqualTo("Lisa Lyssnare");
        assertThat(caller.spexflixUser()).isFalse();
    }

    @Test
    void accessToSpexflixShowsInTheCaller() {
        assertThat(CallerService.fromJwt(jwt("s-1", "lisa"), List.of("ROLE_fgv-spexify_USER", "ROLE_fgv-spexflix_USER")).spexflixUser()).isTrue();
    }

    @Test
    void aServiceAccountWithoutSubjectIsNamedByItsClient() {
        final Caller caller = CallerService.fromJwt(jwt(null, null), List.of("ROLE_fgv-spexify_SPEXFLIX"));

        assertThat(caller.subject()).isEqualTo("client:fgv-spexify");
        assertThat(caller.isSpexflixService()).isTrue();
        assertThat(caller.isUser()).isFalse();
    }

    @Test
    void withoutATokenTheCallerIsUnauthenticated() {
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> service.current()).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThat(service.currentIfAny()).isEmpty();
    }

    @Test
    void aFirstCallerIsRecordedAndARaceWithAnotherRequestIsRetried() {
        final Caller caller = new Caller("s-1", "lisa", "Lisa", Set.of(Role.USER), false);
        final AppUser existing = new AppUser();

        existing.setId(1L);
        existing.setSubject("s-1");
        existing.setUsername("lisa");
        existing.setDisplayName("Lisa");
        existing.setLastSeenAt(clock.instant());
        when(repository.findBySubject("s-1")).thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
        when(repository.save(any())).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThat(service.record(caller)).isSameAs(existing);
        verify(repository, times(1)).save(any());
    }

    @Test
    void simultaneousFirstRequestsInsertTheCallerOnce() throws Exception {
        final Caller caller = new Caller("s-1", "lisa", "Lisa", Set.of(Role.USER), false);
        final AtomicReference<AppUser> stored = new AtomicReference<>();
        final CountDownLatch start = new CountDownLatch(1);

        when(repository.findBySubject("s-1")).thenAnswer(_ -> Optional.ofNullable(stored.get()));
        when(repository.save(any())).thenAnswer(invocation -> {
            final AppUser user = invocation.getArgument(0);

            Thread.sleep(20);
            if (user.getId() == null) {
                user.setId(1L);
                if (!stored.compareAndSet(null, user)) {
                    throw new DataIntegrityViolationException("duplicate");
                }
            }
            return user;
        });

        try (ExecutorService executor = Executors.newFixedThreadPool(5)) {
            final List<Future<AppUser>> results = java.util.stream.IntStream.range(0, 5)
                    .mapToObj(_ -> executor.submit(() -> {
                        start.await();
                        return service.record(caller);
                    })).toList();

            start.countDown();
            for (final Future<AppUser> result : results) {
                assertThat(result.get().getId()).isEqualTo(1L);
            }
        }
        verify(repository, times(1)).save(any());
    }

    @Test
    void aKnownCallerIsSavedOnlyWhenSomethingChangedOrTenMinutesPassed() {
        final AppUser existing = new AppUser();

        existing.setId(1L);
        existing.setSubject("s-1");
        existing.setUsername("lisa");
        existing.setDisplayName("Lisa");
        existing.setLastSeenAt(clock.instant());
        when(repository.findBySubject("s-1")).thenReturn(Optional.of(existing));

        service.record(new Caller("s-1", "lisa", "Lisa", Set.of(Role.USER), false));
        verify(repository, never()).save(any());

        service.record(new Caller("s-1", "lisa", "Lisa Lyssnare", Set.of(Role.USER), false));
        clock.advance(Duration.ofMinutes(11));
        service.record(new Caller("s-1", "lisa", "Lisa Lyssnare", Set.of(Role.USER), false));
        verify(repository, times(2)).save(existing);
        assertThat(existing.getDisplayName()).isEqualTo("Lisa Lyssnare");
        assertThat(existing.getLastSeenAt()).isEqualTo(clock.instant());
    }

    @Test
    void aNewUsernameLeavesNavidromesNameAloneAndIsRememberedForTheApps() {
        final AppUser lisa = user("s-1", "lisa@spexify.test");
        final String navidromeUsername = lisa.getNavidromeUsername();

        service.record(new Caller("s-1", "lisa.ny@spexify.test", "Lisa", Set.of(Role.USER), false));

        assertThat(lisa.getUsername()).isEqualTo("lisa.ny@spexify.test");
        assertThat(lisa.getNavidromeUsername()).isEqualTo(navidromeUsername);
        assertThat(lisa.loginUsernames()).containsExactlyInAnyOrder("lisa.ny@spexify.test", "lisa@spexify.test");

        // And back again
        service.record(new Caller("s-1", "Lisa@spexify.test", "Lisa", Set.of(Role.USER), false));
        assertThat(lisa.loginUsernames()).containsExactlyInAnyOrder("Lisa@spexify.test", "lisa.ny@spexify.test");
    }

    @Test
    void aUsernameSomeoneElseIsRecordedWithIsTakenOverWithNothingElseOfTheirs() {
        final AppUser stale = user("s-old", "lisa@spexify.test");

        when(repository.findBySubject("s-new")).thenReturn(Optional.empty());

        final AppUser created = service.record(new Caller("s-new", "lisa@spexify.test", "Lisa", Set.of(Role.USER), false));

        assertThat(created).isNotSameAs(stale);
        assertThat(created.getUsername()).isEqualTo("lisa@spexify.test");
        assertThat(created.getNavidromeUsername()).isNotEqualTo(stale.getNavidromeUsername());
        assertThat(stale.getUsername()).isNull();
        assertThat(stale.shownUsername()).isEqualTo("lisa@spexify.test");
        verify(repository).saveAndFlush(stale);
    }

    private AppUser user(final String subject, final String username) {
        final AppUser user = new AppUser();

        user.setId(1L);
        user.setSubject(subject);
        user.setUsername(username);
        user.setDisplayName("Lisa");
        user.setLastSeenAt(clock.instant());
        lenient().when(repository.findBySubject(subject)).thenReturn(Optional.of(user));
        lenient().when(repository.findByUsername(username)).thenReturn(Optional.of(user));
        return user;
    }
}
