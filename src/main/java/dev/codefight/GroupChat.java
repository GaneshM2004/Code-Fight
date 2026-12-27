package dev.codefight;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Component
class GroupChat {
    record Line(String id,UUID sender,int slot,String handle,String text,boolean reported) {}
    private final StringRedisTemplate redis;
    private final RateLimiter limits;
    private static final DefaultRedisScript<List> READ=new DefaultRedisScript<>("""
        local now=redis.call('TIME')
        local cutoff=(tonumber(now[1])-7200)*1000+math.floor(tonumber(now[2])/1000)
        redis.call('XTRIM',KEYS[1],'MINID',tostring(cutoff)..'-0')
        local rows=redis.call('XRANGE',KEYS[1],'-','+')
        local data={}
        for _,row in ipairs(rows) do
            table.insert(data,row[1])
            for _,n in ipairs({2,4,6,8}) do table.insert(data,row[2][n]) end
        end
        return data
        """,List.class);
    private static final DefaultRedisScript<String> APPEND=new DefaultRedisScript<>("""
        for _,row in ipairs(redis.call('XRANGE',KEYS[1],'-','+')) do
            if row[2][2]==ARGV[1] and row[2][10]==ARGV[5] then return row[1] end
        end
        local id=redis.call('XADD',KEYS[1],'MAXLEN','100','*','sender',ARGV[1],'slot',ARGV[2],
            'handle',ARGV[3],'text',ARGV[4],'retry',ARGV[5])
        redis.call('EXPIRE',KEYS[1],7200)
        return id
        """,String.class);
    GroupChat(StringRedisTemplate redis,RateLimiter limits) {
        this.redis=redis;
        this.limits=limits;
    }
    private String key(UUID room) { return "group:{"+room+"}:chat"; }
    void clear(UUID room) { redis.delete(List.of(key(room),key(room)+":flags")); }

    void send(UUID room,UUID guest,Groups.Person from,UUID retry,String message) {
        if (from.silenced()) throw new LobbyFailure(FORBIDDEN,"The host has muted you.");
        if (retry==null || message==null || message.isBlank() || message.length()>500
                || message.chars().anyMatch(c->Character.isISOControl(c) && c!='\n'))
            throw new LobbyFailure(BAD_REQUEST,"Send 1 to 500 characters.");
        if (!limits.allow("chat:"+guest,5,10) || !limits.allow("chat-room:"+room,20,10))
            throw new LobbyFailure(TOO_MANY_REQUESTS,"Too many messages. Wait a moment.");
        redis.execute(APPEND,List.of(key(room)),from.id().toString(),Integer.toString(from.slot()),
                from.handle(),message.strip(),retry.toString());
    }

    void moderate(UUID room,UUID guest,String line,boolean remove) {
        if (line==null || !line.matches("[0-9]{1,18}-[0-9]{1,12}")) throw new LobbyFailure(BAD_REQUEST,"Invalid message");
        if (!remove && !limits.allow("report:"+guest,3,60)) throw new LobbyFailure(TOO_MANY_REQUESTS,"Report limit reached");
        redis.execute(new DefaultRedisScript<>("""
            if #redis.call('XRANGE',KEYS[1],ARGV[1],ARGV[1])==0 then return 0 end
            if ARGV[2]=='delete' then
                redis.call('ZREM',KEYS[2],ARGV[1])
                return redis.call('XDEL',KEYS[1],ARGV[1])
            end
            redis.call('ZADD',KEYS[2],redis.call('TIME')[1],ARGV[1])
            redis.call('ZREMRANGEBYRANK',KEYS[2],0,-101)
            redis.call('EXPIRE',KEYS[2],7200)
            return 1
            """,Long.class),List.of(key(room),key(room)+":flags"),line,remove ? "delete" : "flag");
    }

    List<Line> read(UUID room,boolean host) {
        var flags=host ? redis.opsForZSet().range(key(room)+":flags",0,-1) : java.util.Set.of();
        var rows=redis.execute(READ,List.of(key(room)));
        var lines=new java.util.ArrayList<Line>();
        for (int i=0;i<rows.size();i+=5) {
            String id=rows.get(i).toString();
            lines.add(new Line(id,UUID.fromString(rows.get(i+1).toString()),Integer.parseInt(rows.get(i+2).toString()),
                    rows.get(i+3).toString(),rows.get(i+4).toString(),flags.contains(id)));
        }
        return lines;
    }
}
