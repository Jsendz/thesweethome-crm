package com.sweethomecompany.crm.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * The single source of "today" for every backend date default (Phase 5
 * design §5). Always Europe/Andorra - never ZoneId.systemDefault(), the
 * JVM/OS TZ setting, a no-argument LocalDate.now(), or anything taken from
 * the request. The server may run in UTC, where a no-argument
 * LocalDate.now() gives yesterday's date between midnight and 01:00/02:00
 * Andorra time. Inject this Clock and call LocalDate.now(clock); tests
 * replace it with a fixed clock (see OfferClockTest).
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Europe/Andorra"));
    }
}
