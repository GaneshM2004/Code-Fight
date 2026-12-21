-- PostgreSQL owns active seats. Release only this proposal, after commit.
local n = 0
for i = 2, 3 do
  if redis.call('HGET', KEYS[1], ARGV[i]) == 'P:' .. ARGV[1] then
    n = n + redis.call('HDEL', KEYS[1], ARGV[i])
  end
end
redis.call('XACK', KEYS[2], ARGV[5], ARGV[4])
redis.call('XDEL', KEYS[2], ARGV[4])
return n
