package com.scotland.propertyagent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.Locale;

@Slf4j
@SpringBootApplication
@EnableScheduling
public class PropertyAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(PropertyAgentApplication.class, args);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent event) {
        Environment env = event.getApplicationContext().getEnvironment();
        String port = env.getProperty("local.server.port", env.getProperty("server.port", "8080"));
        String logFile = env.getProperty("logging.file.name", "./logs/property-agent.log");
        String consoleThreshold = env.getProperty("logging.console.threshold", "WARN");
        String durationText = event.getTimeTaken() != null
            ? String.format(Locale.ROOT, " in %.2fs", event.getTimeTaken().toMillis() / 1000.0)
            : "";

        log.info("Scotland Properties AI Agent started successfully{} | Local URL: http://localhost:{} | Log file: {} (console threshold: {})",
            durationText, port, logFile, consoleThreshold);
    }
}
