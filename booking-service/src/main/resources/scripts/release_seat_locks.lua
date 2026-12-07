-- Release only the locks still owned by the token (compare-and-delete), keeping the index in sync.
-- KEYS[1] : index ZSET, KEYS[2..n] : seat-leg keys; ARGV[1] : token; ARGV[2..n] : index members
local released = 0
for i = 2, #KEYS do
    if redis.call('GET', KEYS[i]) == ARGV[1] then
        redis.call('DEL', KEYS[i])
        redis.call('ZREM', KEYS[1], ARGV[i])
        released = released + 1
    end
end
return released
