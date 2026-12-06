package com.fortis.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import com.fortis.common.SchedulingConfig;

class VoiceSchedulingTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner().withUserConfiguration(SchedulingConfig.class,VoiceCallCleanupJob.class)
                .withBean(VoiceRepository.class,()->mock(VoiceRepository.class)).withBean(Clock.class,Clock::systemUTC);
    }
    @Test void disabledWorkersDoNotScheduleCleanup() {
        context().withPropertyValues("fortis.workers.enabled=false").run(c->assertThat(c).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class));
    }
    @Test void enabledWorkersScheduleExactlyOneCleanupTask() {
        context().withPropertyValues("fortis.workers.enabled=true").run(c->{
            assertThat(c).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class);
            assertThat(c.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).hasSize(1);
        });
    }
}
