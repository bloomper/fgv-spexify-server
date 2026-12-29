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

package nu.fgv.spexify.server.navidrome;

import nu.fgv.spexify.server.user.AppUser;
import nu.fgv.spexify.server.user.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

/**
 * Usernames in place of Navidrome's names, in both formats.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class NavidromeUsernamesTest {

    @Mock
    private AppUserRepository repository;
    private NavidromeUsernames usernames;

    @BeforeEach
    void setUp() {
        final AppUser olle = new AppUser();

        olle.setUsername("olle&son@spexify.test");
        olle.setNavidromeUsername("nd-olle");
        usernames = new NavidromeUsernames(repository, JsonMapper.builder().build());
        lenient().when(repository.findByNavidromeUsernameIn(any())).thenReturn(List.of(olle));
        lenient().when(repository.findByUsername("olle&son@spexify.test")).thenReturn(Optional.of(olle));
    }

    private String shown(final String body, final boolean xml) {
        return new String(usernames.toShown(body.getBytes(StandardCharsets.UTF_8), xml, "nd-lisa", "lisa@spexify.test"), StandardCharsets.UTF_8);
    }

    @Test
    void ownersInJsonAreUsernamesAndTitlesAreLeftAlone() {
        assertThat(shown("""
                {"playlist":[{"name":"\\"owner\\":\\"nd-lisa\\" Å","owner":"nd-lisa","comment":"nd-lisa"},{"owner" : "nd-olle"},{"owner":"nd-okänd"}]}""", false))
                .isEqualTo("""
                        {"playlist":[{"name":"\\"owner\\":\\"nd-lisa\\" Å","owner":"lisa@spexify.test","comment":"nd-lisa"},{"owner":"olle&son@spexify.test"},{"owner":"nd-okänd"}]}""");
    }

    @Test
    void ownersInXmlAreUsernamesAndTitlesAreLeftAlone() {
        assertThat(shown("""
                <playlist name="owner=&#34;nd-lisa&#34; Å" owner="nd-lisa" comment="nd-lisa"/><user username="ND-Olle"/>""", true))
                .isEqualTo("""
                        <playlist name="owner=&#34;nd-lisa&#34; Å" owner="lisa@spexify.test" comment="nd-lisa"/><user username="olle&amp;son@spexify.test"/>""");
    }

    @Test
    void aUserIsAskedForByTheirNameInNavidrome() {
        assertThat(usernames.toNavidrome("Lisa@spexify.test", "lisa@spexify.test", "nd-lisa")).isEqualTo("nd-lisa");
        assertThat(usernames.toNavidrome("olle&son@spexify.test", "lisa@spexify.test", "nd-lisa")).isEqualTo("nd-olle");
        assertThat(usernames.toNavidrome("ingen", "lisa@spexify.test", "nd-lisa")).isEqualTo("ingen");
    }
}
