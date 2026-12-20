package io.fintech.patterns.common.time

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration
class ClockConfig {

    @Bean
    @ConditionalOnMissingBean
    fun utcClock(): Clock = Clock.systemUTC()
}
