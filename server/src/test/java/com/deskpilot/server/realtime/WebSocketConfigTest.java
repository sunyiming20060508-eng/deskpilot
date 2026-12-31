package com.deskpilot.server.realtime;

import com.deskpilot.server.config.DeskPilotProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WebSocketConfigTest {
    @Test
    void businessSchedulerUsesConfiguredPoolIndependentlyOfHeartbeat() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withPropertyValues("spring.task.scheduling.pool.size=4")
                .withBean(DeskPilotProperties.class, DeskPilotProperties::new)
                .withBean(StompAuthChannelInterceptor.class, () -> mock(StompAuthChannelInterceptor.class))
                .withUserConfiguration(WebSocketConfig.class)
                .run(context -> {
                    var business = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                    var heartbeat = context.getBean("webSocketHeartbeatScheduler", ThreadPoolTaskScheduler.class);
                    assertThat(context.getBean(TaskScheduler.class)).isSameAs(business);
                    assertThat(business.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(4);
                    assertThat(heartbeat.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(2);
                });
    }
}
