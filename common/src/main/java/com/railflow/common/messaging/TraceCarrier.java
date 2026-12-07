package com.railflow.common.messaging;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Carries a trace across an asynchronous boundary (the outbox table) as a W3C {@code traceparent} string.
 * Works with no tracer at all (tests, tracing disabled): it then simply carries nothing.
 */
public class TraceCarrier {

    public static final String TRACEPARENT = "traceparent";
    private final Tracer tracer;
    private final Propagator propagator;

    public TraceCarrier(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public static TraceCarrier noop() {
        return new TraceCarrier(null, null);
    }

    public String currentTraceParent() {
        if (tracer == null || propagator == null || tracer.currentSpan() == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(tracer.currentSpan().context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** Runs {@code work} inside a new span that continues the stored trace (or a fresh one if there is none). */
    public <T> T continueTrace(String traceParent, String spanName, Supplier<T> work) {
        if (tracer == null || propagator == null) {
            return work.get();
        }
        Span.Builder builder = traceParent == null ? tracer.spanBuilder()
                : propagator.extract(Map.of(TRACEPARENT, traceParent), Map::get);
        Span span = builder.name(spanName).kind(Span.Kind.PRODUCER).start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return work.get();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
