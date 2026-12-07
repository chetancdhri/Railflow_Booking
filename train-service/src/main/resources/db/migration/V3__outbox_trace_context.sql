-- W3C traceparent of the request that produced the event, restored by the outbox relay
ALTER TABLE outbox_events ADD COLUMN trace_parent VARCHAR(64);
