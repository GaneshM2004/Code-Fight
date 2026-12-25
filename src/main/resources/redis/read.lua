-- A single logical consumer per deployment. The PEL records deliveries until DB commit.
local stream, group, consumer = KEYS[1], ARGV[1], 'matchmaker'
local function read()
  return redis.pcall('XREADGROUP', 'GROUP', group, consumer, 'COUNT', 32, 'STREAMS', stream, '>')
end
local fresh = read()
if fresh and fresh.err then
  if not string.find(fresh.err, 'NOGROUP') then return fresh end
  redis.call('XGROUP', 'CREATE', stream, group, '0', 'MKSTREAM')
  fresh = read()
  if fresh and fresh.err then return fresh end
end
local retry = redis.call('XAUTOCLAIM', stream, group, consumer, ARGV[2], ARGV[3], 'COUNT', 16)
local result = {retry[1]}
local function append(entries)
  for _, entry in ipairs(entries) do
    local values = entry[2] -- id, uuid, a, guest, b, guest, [tier, difficulty]
    table.insert(result, table.concat({entry[1], values[2], values[4], values[6], values[8] or 'ANY'}, '|'))
  end
end
append(retry[2])
if fresh then append(fresh[1][2]) end
return result
