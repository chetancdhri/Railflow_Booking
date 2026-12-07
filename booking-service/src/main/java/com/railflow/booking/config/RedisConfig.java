package com.railflow.booking.config;

import com.railflow.booking.realtime.AvailabilityBroadcaster;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class RedisConfig {

    @Bean
    public RedisMessageListenerContainer availabilityListenerContainer(RedisConnectionFactory factory,
                                                                       AvailabilityBroadcaster broadcaster) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener(broadcaster, new PatternTopic(AvailabilityBroadcaster.CHANNEL_PREFIX + "*"));
        return container;
    }
}
