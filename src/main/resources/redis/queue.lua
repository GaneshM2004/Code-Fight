-- An unqualified Q:<ticket> is an ANY ticket, including pre-upgrade entries.
local state, exp, seq = KEYS[2], KEYS[3], KEYS[4]
local queues = {ANY=KEYS[1], EASY=KEYS[5], MEDIUM=KEYS[6], HARD=KEYS[7]}
local op, g, ticket, tier = ARGV[1], ARGV[2], ARGV[3], ARGV[4]
if not queues[tier] then return redis.error_reply('invalid tier') end
local t = redis.call('TIME')
local now = tonumber(t[1])*1000 + math.floor(tonumber(t[2])/1000)
local s = redis.call('HGET',state,g)
if s and string.sub(s,1,2)=='P:' then return s end
local function remove()
  for _,q in pairs(queues) do redis.call('ZREM',q,g) end
  redis.call('ZREM',exp,g)
  redis.call('HDEL',state,g)
end
if s and tonumber(redis.call('ZSCORE',exp,g) or '0')<=now then remove(); s=false end
if op=='STATUS' or (op=='JOIN' and s) then return s or 'IDLE' end
if op=='JOIN' then
  s = 'Q:'..ticket..(tier=='ANY' and '' or ':'..tier)
  redis.call('ZADD',queues[tier],redis.call('INCR',seq),g)
  redis.call('HSET',state,g,s)
elseif op=='BEAT' or op=='CANCEL' then
  if not s then return 'GONE' end
  if string.match(s,'^Q:([^:]+)')~=ticket then return 'STALE' end
  if op=='CANCEL' then remove(); return 'CANCELLED' end
else
  return redis.error_reply('invalid action')
end
redis.call('ZADD',exp,now+15000,g)
return s
