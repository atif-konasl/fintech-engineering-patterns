-- Atomic Redis Sliding Window Log rate limiter using a Sorted Set (ZSET).
-- Eliminates fixed-window boundary bursts with exact rolling-window counting.
-- KEYS[1] = sliding window zset key
-- ARGV[1] = max_requests in window
-- ARGV[2] = window_millis
-- ARGV[3] = current epoch time in milliseconds
-- ARGV[4] = unique request member ID
-- Returns: { allowed (1 or 0), remaining_requests (int), retry_after_millis (int) }

local key = KEYS[1]
local max_requests = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local now_ms = tonumber(ARGV[3])
local member = ARGV[4]

local window_start = now_ms - window_ms
redis.call('ZREMRANGEBYSCORE', key, '-inf', window_start)

local current_count = redis.call('ZCARD', key)

if current_count < max_requests then
    redis.call('ZADD', key, now_ms, member)
    redis.call('PEXPIRE', key, window_ms + 1000)
    local remaining = max_requests - current_count - 1
    return { 1, remaining, 0 }
else
    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
    local retry_after_ms = window_ms
    if oldest ~= nil and #oldest >= 2 then
        local oldest_ts = tonumber(oldest[2])
        retry_after_ms = math.max(1, (oldest_ts + window_ms) - now_ms)
    end
    redis.call('PEXPIRE', key, window_ms + 1000)
    return { 0, 0, retry_after_ms }
end
