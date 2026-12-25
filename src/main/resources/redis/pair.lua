local state, exp, stream = KEYS[2], KEYS[3], KEYS[4]
local queues = {ANY=KEYS[1], EASY=KEYS[5], MEDIUM=KEYS[6], HARD=KEYS[7]}
local t = redis.call('TIME')
local now = tonumber(t[1])*1000 + math.floor(tonumber(t[2])/1000)
local function remove(g)
  for _,q in pairs(queues) do redis.call('ZREM',q,g) end
  redis.call('ZREM',exp,g)
  local s = redis.call('HGET',state,g) or ''
  if string.sub(s,1,2)=='Q:' then redis.call('HDEL',state,g) end
end
local dead = redis.call('ZRANGEBYSCORE',exp,'-inf',now,'LIMIT',0,32)
for _,g in ipairs(dead) do remove(g) end
if #dead==32 then return 'MORE' end

-- Two heads per lane suffice. Choose the oldest player who has a compatible rival,
-- then the oldest such rival. Never silently widen a specific request.
local heads = {}
for tier,q in pairs(queues) do
  local entries = redis.call('ZRANGE',q,0,1,'WITHSCORES')
  for i=1,#entries,2 do
    local g = entries[i]
    local s = redis.call('HGET',state,g) or ''
    if string.sub(s,1,2)~='Q:' or not redis.call('ZSCORE',exp,g) then
      remove(g)
      return 'MORE'
    end
    table.insert(heads,{guest=g, tier=tier, seq=tonumber(entries[i+1])})
  end
end
table.sort(heads,function(a,b) return a.seq<b.seq end)
for i,a in ipairs(heads) do
  for j=i+1,#heads do
    local b = heads[j]
    if a.guest~=b.guest and (a.tier==b.tier or a.tier=='ANY' or b.tier=='ANY') then
      local tier = a.tier=='ANY' and b.tier or a.tier
      local id = ARGV[1]
      redis.call('XADD',stream,'*','id',id,'a',a.guest,'b',b.guest,'tier',tier)
      remove(a.guest)
      remove(b.guest)
      redis.call('HSET',state,a.guest,'P:'..id,b.guest,'P:'..id)
      return 'PAIRED'
    end
  end
end
return 'WAIT'
