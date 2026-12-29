package com.fintech.payments.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

/**
 * Spring Boot entrypoint. Domain and use-case implementations stay plain Java; this
 * class only starts the composition root. The default profile is {@code local}, which
 * activates every role so {@code ./gradlew run} boots out of the box.
 */
@SpringBootApplication
@ComponentScan({
        "com.fintech.payments.bootstrap",
        "com.fintech.payments.adapter.web"
})
public class PaymentsApplication {
    public static void main(String[] args) {
        JavaTimers.warnIfLate();
        SpringApplication.run(PaymentsApplication.class, args);
    }
}
