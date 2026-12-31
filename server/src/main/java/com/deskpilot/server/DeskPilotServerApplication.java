package com.deskpilot.server;

import com.deskpilot.server.config.DeskPilotProperties;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
@MapperScan({"com.deskpilot.server.**.mapper", "com.deskpilot.server.common.idempotency"})
@EnableConfigurationProperties(DeskPilotProperties.class)
public class DeskPilotServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(DeskPilotServerApplication.class, args);
    }
}
