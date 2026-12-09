package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.DddmlSyncRequest;
import com.springairag.core.properties.RagDomainModelProperties;
import com.springairag.core.service.CollectionIdentityResolver;
import com.springairag.core.service.DocumentMutationService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Guard unit tests for {@link DddmlSyncService} post-merge P1 hardening.
 */
class DddmlSyncServiceGuardTest {

    @Test
    void syncFileRejectsProjectGraphWhenEmbedUnitsDisabled() {
        ObjectMapper objectMapper = new ObjectMapper();
        RagDomainModelProperties props = new RagDomainModelProperties();
        DddmlYamlParser parser = new DddmlYamlParser(objectMapper, props);
        DddmlUnitDecomposer decomposer = new DddmlUnitDecomposer(objectMapper, props);
        DocumentMutationService mutationService = mock(DocumentMutationService.class);
        CollectionIdentityResolver collectionResolver = mock(CollectionIdentityResolver.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

        DddmlSyncService service = new DddmlSyncService(
                parser,
                decomposer,
                mutationService,
                collectionResolver,
                jdbcTemplate,
                objectMapper,
                txManager);

        DddmlSyncRequest request = new DddmlSyncRequest();
        request.setCollectionKey("dddml-col");
        request.setFilePath("order.yaml");
        request.setYamlContent("""
                aggregates:
                  Order:
                    description: Order aggregate
                """);
        request.setEmbedUnits(false);
        request.setProjectGraph(true);

        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> service.syncFile(request));
        assertTrue(ex.getMessage().contains("projectGraph=true requires embedUnits=true"));
        verifyNoInteractions(collectionResolver, mutationService, jdbcTemplate);
    }
}
