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
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts usernames in place of the names Navidrome knows users by. Navidrome's names never change and are nothing to show
 * ({@link AppUser#getNavidromeUsername()}); its answers name the owner of a playlist and whose queue, bookmark or
 * account it is, and apps compare those with the username they logged in with.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Component
public class NavidromeUsernames {

    /**
     * The endpoints whose answers name users, in lower case.
     */
    static final Set<String> ENDPOINTS = Set.of("getplaylists", "getplaylist", "createplaylist", "getuser", "getnowplaying",
            "getplayqueue", "getplayqueuebyindex", "getbookmarks", "getshares");
    // A quote inside a value is escaped in both formats, so a title cannot look like one of these
    private static final Pattern XML = Pattern.compile("(?<=\\s)(owner|username)=\"([^\"]*)\"");
    private static final Pattern JSON = Pattern.compile("\"(owner|username)\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");

    private final AppUserRepository repository;
    private final JsonMapper jsonMapper;

    public NavidromeUsernames(final AppUserRepository repository, final JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    private static String key(final String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * The name Navidrome knows someone by, for a request about a user; a username nobody has is passed on as it is.
     *
     * @param username          the username asked for
     * @param own               the username the caller logged in with
     * @param navidromeUsername the caller's name in Navidrome
     */
    String toNavidrome(final String username, final String own, final String navidromeUsername) {
        return username.equalsIgnoreCase(own) ? navidromeUsername
                : repository.findByUsername(username).map(AppUser::getNavidromeUsername).orElse(username);
    }

    /**
     * An answer with everyone's username in place of their name in Navidrome.
     *
     * @param navidromeUsername the caller's name in Navidrome
     * @param own               the username the caller logged in with
     */
    byte[] toShown(final byte[] body, final boolean xml, final String navidromeUsername, final String own) {
        final String text = new String(body, StandardCharsets.UTF_8);
        final Matcher matcher = (xml ? XML : JSON).matcher(text);
        final Set<String> names = new HashSet<>();

        while (matcher.find()) {
            names.add(decode(matcher.group(2), xml));
        }
        if (names.isEmpty()) {
            return body;
        }

        final Map<String, String> shown = new HashMap<>();

        repository.findByNavidromeUsernameIn(names).forEach(user -> shown.put(key(user.getNavidromeUsername()), user.shownUsername()));
        shown.put(key(navidromeUsername), own);
        return matcher.reset().replaceAll(match -> {
            final String username = shown.get(key(decode(match.group(2), xml)));

            return Matcher.quoteReplacement(username == null ? match.group()
                    : xml ? "%s=\"%s\"".formatted(match.group(1), HtmlUtils.htmlEscape(username, StandardCharsets.UTF_8.name()))
                    : "\"%s\":%s".formatted(match.group(1), jsonMapper.writeValueAsString(username)));
        }).getBytes(StandardCharsets.UTF_8);
    }

    private String decode(final String value, final boolean xml) {
        return xml ? HtmlUtils.htmlUnescape(value) : jsonMapper.readValue(value, String.class);
    }
}
