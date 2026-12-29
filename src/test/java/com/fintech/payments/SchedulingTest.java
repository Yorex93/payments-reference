package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A job that has to wait for another's thread could leave ledger postings undelivered. */
@SpringBootTest(classes = PaymentsApplication.class, properties = "payments.demo.run=false")
class SchedulingTest {
    @Autowired
    private ScheduledAnnotationBeanPostProcessor jobs;
    @Autowired
    private ThreadPoolTaskScheduler scheduler;

    @Test
    void everyJobHasAThread() {
        var count = jobs.getScheduledTasks().size();
        var threads = scheduler.getScheduledThreadPoolExecutor().getCorePoolSize();

        assertTrue(count >= 6 && threads >= count, count + " jobs on " + threads + " threads");
    }
}
