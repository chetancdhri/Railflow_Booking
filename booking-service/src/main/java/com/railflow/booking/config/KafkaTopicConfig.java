package com.railflow.booking.config;

import com.railflow.common.event.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The owning (producing) service declares its topic. Partitioned by aggregate id: ordering is guaranteed per
 * booking/payment/run while consumers scale out to one instance per partition.
 */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic bookingEventsTopic(@Value("${railflow.kafka.partitions:6}") int partitions,
                                     @Value("${railflow.kafka.replicas:1}") short replicas) {
        return TopicBuilder.name(Topics.BOOKING_EVENTS).partitions(partitions).replicas(replicas)
                .config("min.insync.replicas", replicas > 1 ? "2" : "1")
                .config("retention.ms", String.valueOf(7L * 24 * 3600 * 1000))
                .build();
    }
}
