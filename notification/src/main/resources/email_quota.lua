-- Sliding-window email quota check using a sorted set.
-- KEYS[1]  = sorted set key (e.g. "email_quota:global")
-- ARGV[1]  = current time in milliseconds
-- ARGV[2]  = window size in milliseconds
-- ARGV[3]  = quota threshold (stop sending at this count)
-- ARGV[4]  = unique member ID for this send attempt (UUID)
--
-- Returns: { currentCount, allowed }
--   allowed = 1 → send is permitted (entry added)
--   allowed = 0 → quota threshold reached or exceeded, send must be skipped

local quotaKey  = KEYS[1]
local nowMs     = tonumber(ARGV[1])
local windowMs  = tonumber(ARGV[2])
local threshold = tonumber(ARGV[3])
local memberId  = ARGV[4]

-- Remove entries that have fallen outside the rolling window
redis.call("ZREMRANGEBYSCORE", quotaKey, "-inf", nowMs - windowMs)

local count = tonumber(redis.call("ZCARD", quotaKey))

if count >= threshold then
    return { count, 0 }
end

-- Record this send with the current timestamp as score
redis.call("ZADD", quotaKey, nowMs, memberId)
-- Keep the key alive for slightly longer than the window so ZREMRANGEBYSCORE
-- can always clean it up on the next call.
redis.call("EXPIRE", quotaKey, math.ceil(windowMs / 1000) + 60)

return { count + 1, 1 }

