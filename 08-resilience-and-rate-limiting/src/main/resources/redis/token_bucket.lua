-- Atomic Redis Token Bucket rate limiter.
-- KEYS[1] = bucket hash key
-- ARGV[1] = capacity (max burst tokens)
-- ARGV[2] = refill rate (tokens per second, float)
-- ARGV[3] = current epoch time in milliseconds
-- ARGV[4] = requested tokens (typically 1)
-- Returns: { allowed (1 or 0), remaining_tokens (int), retry_after_millis (int) }

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refill_rate = tonumber(ARGV[2])
local now_ms = tonumber(ARGV[3])
local requested = tonumber(ARGV[4])

local data = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(data[1])
local last_ts = tonumber(data[2])

if tokens == nil or last_ts == nil then
    tokens = capacity
    last_ts = now_ms
else
    local elapsed_sec = math.max(0, (now_ms - last_ts) / 1000.0)
    tokens = math.min(capacity, tokens + (elapsed_sec * refill_rate))
    last_ts = now_ms
end

local allowed = 0
local retry_after_ms = 0

if tokens >= requested then
    allowed = 1
    tokens = tokens - requested
else
    allowed = 0
    local deficit = requested - tokens
    retry_after_ms = math.ceil((deficit / refill_rate) * 1000.0)
end

local ttl_ms = math.max(1000, math.ceil((capacity / refill_rate) * 2000.0))
redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(last_ts))
redis.call('PEXPIRE', key, ttl_ms)

return { allowed, math.floor(tokens), retry_after_ms }
