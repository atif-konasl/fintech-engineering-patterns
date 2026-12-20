-- Atomically releases the lock only if the caller still owns it.
-- Prevents a stalled worker from accidentally deleting another worker's active lock.
-- KEYS[1] = lock key
-- ARGV[1] = unique owner token
-- Returns: 1 if released, 0 if lock expired or belongs to another owner.
if redis.call('GET', KEYS[1]) == ARGV[1] then
    return redis.call('DEL', KEYS[1])
end
return 0
