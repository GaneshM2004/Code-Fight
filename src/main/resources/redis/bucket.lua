-- Integer credits. One token costs one refill window in milliseconds.
local cap, window = tonumber(ARGV[1]), tonumber(ARGV[2])
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local fields = redis.call('HMGET', KEYS[1], 'balance', 'at')
local elapsed = math.max(0, now - tonumber(fields[2] or now))
local balance = math.min(cap * window, tonumber(fields[1] or (cap * window)) + elapsed * cap)
local allowed = 0
if balance >= window then
  balance = balance - window
  allowed = 1
end
redis.call('HSET', KEYS[1], 'balance', balance, 'at', now)
redis.call('PEXPIRE', KEYS[1], window * 2)
return allowed
