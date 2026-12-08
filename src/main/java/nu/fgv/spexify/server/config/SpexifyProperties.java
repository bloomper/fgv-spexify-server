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

package nu.fgv.spexify.server.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Spexify's settings under {@code spexify.*}.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ConfigurationProperties(prefix = "spexify")
public record SpexifyProperties(String timeZone,
                                Imports imports,
                                Keycloak keycloak,
                                Security security,
                                Media media,
                                Navidrome navidrome,
                                Crypto crypto,
                                Spexipedia spexipedia,
                                Spexflix spexflix,
                                Data data) {

    public record Keycloak(String url, String realm, String serviceClientId, String serviceClientSecret) {
    }

    public record Security(List<String> authorizedParties, Duration accessCache) {
    }

    /**
     * Where media lies, and the signed links that serve it from the API's public address without a token.
     */
    public record Media(Path root, DataSize maxTrackSize, String publicUrl, String signingKey, Duration linkLifetime) {
    }

    public record Navidrome(String url, String systemUser) {
    }

    public record Crypto(String appPasswordEncryptionKey) {
    }

    /**
     * @param graphqlUrl            Spexipedia's GraphQL API, e.g. {@code http://spexipedia-api:8080/api/graphql}
     * @param webUrl                Spexipedia's web, for links to its pages; empty for none
     * @param syncEnabled           whether to follow its change feed
     * @param lyricsCreditKind      the credit kind whose credits are a track's lyrics author for browsing (by default
     *                              Spexipedia's default kind Lyrics); a number's other credits are shown by their kind
     * @param arrangementCreditKind the credit kind whose credits are a track's arranger (by default Arrangement)
     * @param mediaUrl              where to fetch Spexipedia's images (posters) from instead of the public address they
     *                              have, e.g. {@code http://spexipedia-media} on the shared network; empty to use the
     *                              public address. Behind Cloudflare Access (staging) the public one answers a server
     *                              with a login page
     */
    public record Spexipedia(String graphqlUrl, String webUrl, boolean syncEnabled, @Nullable String lyricsCreditKind,
                             @Nullable String arrangementCreditKind, @Nullable String mediaUrl) {
    }

    public record Spexflix(String graphqlUrl) {
    }

    public record Data(boolean importSampleData, String sampleDataSize,
                       String sampleAppPassword) {
    }

    /**
     * @param root      files received through the import API, {@code files/<sha256>}
     * @param keepFiles how long a received file is kept when no batch uses it
     */
    public record Imports(java.nio.file.Path root, java.time.Duration keepFiles) {
    }
}
