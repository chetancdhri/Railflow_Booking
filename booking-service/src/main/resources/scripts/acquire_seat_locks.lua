-- Atomically acquire every seat-leg lock of a booking, or none of them (all-or-nothing).
-- KEYS[1]      : per-run index ZSET (member = "<seat>:<leg>", score = expiry epoch ms)
-- KEYS[2..n]   : seat-leg lock keys, all sharing the {run:<id>} hash tag (Redis Cluster safe)
-- ARGV[1]      : owner token
-- ARGV[2]      : ttl in milliseconds
-- ARGV[3..n+1] : index members, parallel to KEYS[2..n]
-- Returns the list of conflicting members (empty list == acquired). Re-entrant for the same token.
local token = ARGV[1]
local ttl = tonumber(ARGV[2])
local conflicts = {}
for i = 2, #KEYS do
    local holder = redis.call('GET', KEYS[i])
    if holder and holder ~= token then
        conflicts[#conflicts + 1] = ARGV[i + 1]
    end
end
if #conflicts > 0 then
    return conflicts
end
local t = redis.call('TIME')
local expiry = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000) + ttl
for i = 2, #KEYS do
    redis.call('SET', KEYS[i], token, 'PX', ttl)
    redis.call('ZADD', KEYS[1], expiry, ARGV[i + 1])
end
if redis.call('PTTL', KEYS[1]) < ttl then
    redis.call('PEXPIRE', KEYS[1], ttl)
end
return conflicts
