-- Atomically acquires a lock with TTL and increments a monotonic fencing token counter.
-- KEYS[1] = lock key
-- KEYS[2] = fencing token sequence key
-- ARGV[1] = unique owner token
-- ARGV[2] = TTL in milliseconds
-- Returns: positive fencing token (> 0) if acquired, or 0 if already locked.
local acquired = redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2])
if acquired then
    return redis.call('INCR', KEYS[2])
end
return 0
