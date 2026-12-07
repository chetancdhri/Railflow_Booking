package com.railflow.booking.client;

import com.railflow.common.web.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Slf4j
@Component
public class TrainClient {

    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;

    public TrainClient(RestClient trainServiceRestClient, CircuitBreakerFactory<?, ?> cbFactory) {
        this.restClient = trainServiceRestClient;
        this.circuitBreaker = cbFactory.create("train-service");
    }

    public JourneyInfo journey(Long runId, String from, String to) {
        return circuitBreaker.run(() -> restClient.get()
                        .uri("/api/trains/runs/{runId}/journey?from={from}&to={to}", runId, from, to)
                        .retrieve()
                        .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                            throw ApiException.badRequest("INVALID_JOURNEY",
                                    "Train run " + runId + " does not serve " + from + " -> " + to);
                        })
                        .body(JourneyInfo.class),
                ex -> {
                    if (ex instanceof ApiException api) {
                        throw api;
                    }
                    log.warn("train-service unavailable: {}", ex.toString());
                    throw ApiException.unavailable("TRAIN_SERVICE_UNAVAILABLE",
                            "Schedule service is temporarily unavailable, please retry");
                });
    }
}
