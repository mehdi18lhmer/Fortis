package com.fortis.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import com.fortis.common.outbox.Outbox;
import com.fortis.orchestration.Workflows;

/**
 * For slice tests (@WebMvcTest) that @Import a real service but not the database: jobs go to the
 * outbox as usual, without the orchestrator's run record (that needs PostgreSQL).
 */
@TestConfiguration
public class UntrackedWorkflows {

    @Bean
    Workflows workflows(Outbox outbox) {
        return Workflows.untracked(outbox);
    }
}
