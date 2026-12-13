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

package nu.fgv.spexify.server.spex;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A spexare's name as Spexipedia shows it (fgv-spexipedia-web {@code personLabel}): the nicknames in quotes between
 * the given names and the surname, "Bertil ”Basen” Basson". The nickname field may hold several nicknames, comma
 * separated; each is quoted on its own, and one that only repeats a given name or the surname is left out. When
 * Spexipedia sends only the whole name, the surname is taken as its last word (with a particle such as "von" before
 * it). Without a name, the nicknames alone, unquoted.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public final class SpexareName {

    /** The quote around a nickname, as Spexipedia writes it. */
    public static final String QUOTE = "”";

    private static final Locale SWEDISH = Locale.forLanguageTag("sv");
    private static final Set<String> SURNAME_PARTICLES =
            Set.of("af", "av", "da", "de", "del", "der", "di", "du", "la", "le", "van", "von", "zu");

    private SpexareName() {
    }

    public static @Nullable String label(final @Nullable String name, final @Nullable String firstName,
                                         final @Nullable String lastName, final @Nullable String nickname) {
        final List<String> given = words(firstName);
        final List<String> surname = words(lastName);
        final String first;
        final String last;
        final List<String> all;

        if (!given.isEmpty() || !surname.isEmpty()) {
            // A surname alone is shown as the name
            first = String.join(" ", given.isEmpty() ? surname : given);
            last = given.isEmpty() || surname.isEmpty() ? null : String.join(" ", surname);
            all = new ArrayList<>(given);
            all.addAll(surname);
        } else {
            all = words(name);
            int split = all.size() > 1 ? all.size() - 1 : all.size();

            while (split > 1 && SURNAME_PARTICLES.contains(all.get(split - 1).toLowerCase(SWEDISH))) {
                split--;
            }
            first = all.isEmpty() ? null : String.join(" ", all.subList(0, split));
            last = split < all.size() ? String.join(" ", all.subList(split, all.size())) : null;
        }

        final List<String> names = new ArrayList<>(all);

        if (first != null) {
            names.add(first);
        }
        if (last != null) {
            names.add(last);
        }

        final List<String> nicknames = new ArrayList<>();

        for (final String part : (nickname == null ? "" : nickname).split(",")) {
            final String nick = part.strip();

            if (!nick.isEmpty() && names.stream().noneMatch(n -> same(n, nick)) && nicknames.stream().noneMatch(n -> same(n, nick))) {
                nicknames.add(nick);
            }
        }
        if (first == null) {
            return nicknames.isEmpty() ? null : String.join(" ", nicknames);
        }

        final List<String> parts = new ArrayList<>();

        parts.add(first);
        nicknames.forEach(nick -> parts.add(QUOTE + nick + QUOTE));
        if (last != null) {
            parts.add(last);
        }
        return String.join(" ", parts);
    }

    private static List<String> words(final @Nullable String text) {
        return text == null || text.isBlank() ? List.of() : Arrays.asList(text.strip().split("\\s+"));
    }

    private static boolean same(final String a, final String b) {
        return a.strip().toLowerCase(SWEDISH).equals(b.strip().toLowerCase(SWEDISH));
    }
}
