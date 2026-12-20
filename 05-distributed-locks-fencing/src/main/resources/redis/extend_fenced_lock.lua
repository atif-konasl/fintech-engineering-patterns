-- Atomically extends lock TTL only if the caller still owns the lock.
-- KEYS[1] = lock key
-- ARGV[1] = unique owner token
-- ARGV[2] = new TTL in milliseconds
-- Returns: 1 if extended, 0 if lock expired or belongs to another owner.
if redis.call('GET', KEYS[1]) == ARGV[1] then
    return redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return 0
