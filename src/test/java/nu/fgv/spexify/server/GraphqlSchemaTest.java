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

package nu.fgv.spexify.server;

import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.UnExecutableSchemaGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The schema files parse and every type they refer to exists: a slip in a description or a type name otherwise shows
 * only when the application starts.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class GraphqlSchemaTest {

    @Test
    void theSchemaParsesAndAllItsTypesResolve() throws IOException {
        final TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        final var resources = new PathMatchingResourcePatternResolver().getResources("classpath:graphql/*.graphqls");

        assertThat(resources).isNotEmpty();
        for (final var resource : resources) {
            registry.merge(new SchemaParser().parse(resource.getContentAsString(StandardCharsets.UTF_8)));
        }

        final GraphQLSchema schema = UnExecutableSchemaGenerator.makeUnExecutableSchema(registry);

        assertThat(schema.getMutationType().getFieldDefinition("albumsMerge")).isNotNull();
        assertThat(schema.getMutationType().getFieldDefinition("albumSplit")).isNotNull();
        assertThat(schema.getType("AlbumMergeResult")).isNotNull();
        assertThat(schema.getMutationType().getFieldDefinition("collectionsMerge")).isNotNull();
        assertThat(schema.getMutationType().getFieldDefinition("collectionSplit")).isNotNull();
    }
}
