local q, state, exp, seq = KEYS[1], KEYS[2], KEYS[3], KEYS[4]
local op, g, ticket = ARGV[1], ARGV[2], ARGV[3]
if op ~= 'JOIN' and op ~= 'BEAT' and op ~= 'CANCEL' and op ~= 'STATUS' then
  return redis.error_reply('invalid action')
end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local s = redis.call('HGET', state, g)
if s and string.sub(s, 1, 2) == 'P:' then return s end
if s and tonumber(redis.call('ZSCORE', exp, g) or '0') <= now then
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  redis.call('HDEL', state, g)
  s = false
end
if op == 'STATUS' or (op == 'JOIN' and s) then return s or 'IDLE' end
local wanted = 'Q:' .. ticket
if s and s ~= wanted then return 'STALE' end
if not s and op ~= 'JOIN' then return 'GONE' end
if op == 'CANCEL' then
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  redis.call('HDEL', state, g)
  return 'CANCELLED'
end
if not s then
  redis.call('ZADD', q, redis.call('INCR', seq), g)
  redis.call('HSET', state, g, wanted)
end
redis.call('ZADD', exp, now + 15000, g)
return wanted
