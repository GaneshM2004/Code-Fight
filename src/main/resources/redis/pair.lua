local q, state, exp, stream = KEYS[1], KEYS[2], KEYS[3], KEYS[4]
local id = ARGV[1]
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local dead = redis.call('ZRANGEBYSCORE', exp, '-inf', now, 'LIMIT', 0, 32)
for _, g in ipairs(dead) do
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  local s = redis.call('HGET', state, g) or ''
  if string.sub(s, 1, 2) == 'Q:' then redis.call('HDEL', state, g) end
end
if #dead == 32 then return 'MORE' end
local p = redis.call('ZRANGE', q, 0, 1)
if #p < 2 then return 'WAIT' end
for _, g in ipairs(p) do
  local s = redis.call('HGET', state, g) or ''
  if string.sub(s, 1, 2) ~= 'Q:' or not redis.call('ZSCORE', exp, g) then
    redis.call('ZREM', q, g)
    redis.call('ZREM', exp, g)
    if string.sub(s, 1, 2) == 'Q:' then redis.call('HDEL', state, g) end
    return 'MORE'
  end
end
redis.call('XADD', stream, '*', 'id', id, 'a', p[1], 'b', p[2])
redis.call('HSET', state, p[1], 'P:' .. id, p[2], 'P:' .. id)
redis.call('ZREM', q, p[1], p[2])
redis.call('ZREM', exp, p[1], p[2])
return 'PAIRED'
