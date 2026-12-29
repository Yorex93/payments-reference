package com.fintech.payments.bootstrap;

import com.fintech.payments.roles.Demo;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Runs the demonstration after a local boot when {@code payments.demo.run=true}.
 * Tests leave that property false so MockMvc starts a quiet context. After the
 * demonstration the context exits so {@code ./gradlew run} completes.
 */
@Component
@Profile("local")
@ConditionalOnProperty(name = "payments.demo.run", havingValue = "true")
public class DemoRunner implements ApplicationRunner {
    private final ConfigurableApplicationContext context;

    public DemoRunner(ConfigurableApplicationContext context) {
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        Demo.main(args.getSourceArgs());
        SpringApplication.exit(context);
    }
}
