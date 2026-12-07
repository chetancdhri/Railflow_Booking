package com.railflow.train.config;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.train.dto.TrainDtos.JourneyInfo;
import com.railflow.train.dto.TrainDtos.TrainSearchResult;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

/**
 * Typed (non-polymorphic) JSON serializers per cache: human-readable in Redis, safe against gadget-chain
 * deserialization, and independent of Java serialization.
 */
@Configuration
public class CacheConfig {

    public static final String SEARCH = "train-search";
    public static final String JOURNEY = "journey";

    @Bean
    public RedisCacheManagerBuilderCustomizer redisCacheCustomizer(ObjectMapper objectMapper) {
        JavaType searchType = objectMapper.getTypeFactory().constructCollectionType(List.class, TrainSearchResult.class);
        var searchSerializer = new Jackson2JsonRedisSerializer<>(objectMapper, searchType);
        var journeySerializer = new Jackson2JsonRedisSerializer<>(objectMapper, JourneyInfo.class);
        return builder -> builder
                .withCacheConfiguration(SEARCH, RedisCacheConfiguration.defaultCacheConfig()
                        .entryTtl(Duration.ofMinutes(10))
                        .prefixCacheNameWith("rf:")
                        .serializeValuesWith(SerializationPair.fromSerializer(searchSerializer)))
                .withCacheConfiguration(JOURNEY, RedisCacheConfiguration.defaultCacheConfig()
                        .entryTtl(Duration.ofMinutes(30))
                        .prefixCacheNameWith("rf:")
                        .serializeValuesWith(SerializationPair.fromSerializer(journeySerializer)));
    }
}
