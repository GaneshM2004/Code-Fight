local stream, group = KEYS[1], 'judge'
local function read()
    return redis.pcall('XREADGROUP', 'GROUP', group, 'worker', 'COUNT', 1, 'STREAMS', stream, '>')
end
local batch = read()
if batch and batch.err then
    if not string.find(batch.err, 'NOGROUP') then return batch end
    redis.call('XGROUP', 'CREATE', stream, group, '0', 'MKSTREAM')
    batch = read()
end
if batch and batch.err then return batch end
local record
if batch then
    record = batch[1][2][1]
else
    local cursor = redis.call('GET', KEYS[2]) or '0-0'
    local old = redis.call('XAUTOCLAIM', stream, group, 'worker', '45000', cursor, 'COUNT', 1)
    if old[1] ~= cursor then redis.call('SET',KEYS[2],old[1]) end
    record = old[2][1]
end
if record then return record[1] .. '|' .. record[2][2] end
return ''
