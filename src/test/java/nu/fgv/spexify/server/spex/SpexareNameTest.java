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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpexareNameTest {

    @Test
    void theNicknameGoesInQuotesBetweenTheGivenNamesAndTheSurname() {
        assertThat(SpexareName.label("Bertil Erik Basson", "Bertil Erik", "Basson", "Basen")).isEqualTo("Bertil Erik ”Basen” Basson");
    }

    @Test
    void severalNicknamesAreQuotedEachAndRepeatsOfTheNameAreLeftOut() {
        assertThat(SpexareName.label(null, "Bertil", "Basson", "Basen, bertil, Bassen, basen")).isEqualTo("Bertil ”Basen” ”Bassen” Basson");
    }

    @Test
    void withOnlyTheWholeNameTheSurnameIsTheLastWordWithItsParticle() {
        assertThat(SpexareName.label("Carl von Essen", null, null, "Calle")).isEqualTo("Carl ”Calle” von Essen");
        assertThat(SpexareName.label("Anna Andersson", null, null, null)).isEqualTo("Anna Andersson");
        assertThat(SpexareName.label("Cher", null, null, "Ch")).isEqualTo("Cher ”Ch”");
    }

    @Test
    void withoutANameTheNicknamesAloneAndWithoutEitherNothing() {
        assertThat(SpexareName.label(null, null, null, "Bosse")).isEqualTo("Bosse");
        assertThat(SpexareName.label(" ", null, null, " ")).isNull();
    }
}
