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

/**
 * Client roles on {@code fgv-spexify}. {@code EDITOR} and {@code ADMIN} are granted in addition to {@code USER}.
 * {@code SPEXFLIX} is held only by Spexflix's service account.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public enum Role {
    USER,
    EDITOR,
    ADMIN,
    SPEXFLIX,
    /**
     * Spexipedia's service account: which published albums and tracks belong to spex and numbers.
     */
    SPEXIPEDIA,
    /**
     * Spexipedia's service account: telling Spexify that its change feed has something new.
     */
    NOTIFY,
    /**
     * Spexarkivet's service account: which published tracks are recordings of given numbers.
     */
    ARCHIVE,
    /**
     * The import API (Spexipedia's docs/content-import.md, section 4): fgv-content-migration's and Spexipedia's service
     * accounts. It acts as an editor only while an import runs.
     */
    IMPORT
}
