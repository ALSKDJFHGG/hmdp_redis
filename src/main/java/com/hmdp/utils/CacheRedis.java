package com.hmdp.utils;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.*;

@Slf4j
@Component
public class CacheRedis {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public void set(String key, Object value, long time, TimeUnit unit) {
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit);
    }

    /**
     * 逻辑过期解决缓存击穿
     * @param key 键
     * @param value 值
     * @param time 时间
     * @param unit 单位
     */
    public void setWithLogicalExpire(String key, Object value, long time, TimeUnit unit) {
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    public <R, ID> R queryByIdWithOptimistic(String keyPrefix, ID id, Class<R> type,
                                       Function<ID, R> dbFeedback, long time, TimeUnit unit) {
        String key = keyPrefix + id;

        // 查询缓存
        String shopJson = stringRedisTemplate.opsForValue().get(key);

        // 存在返回
        if (StrUtil.isNotBlank(shopJson)) {
            return JSONUtil.toBean(shopJson, type);
        }

        // 不存在返回 null
        if (shopJson != null) {
            return null;
        }

        // 缓存重建
        R object = dbFeedback.apply(id);
        if (BeanUtil.isEmpty(object)) {
            stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        // 存在，写入缓存
        this.set(key, object, time, unit);

        return object;
    }

    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    // 使用逻辑过期解决缓存击穿
    public <R, ID> R queryByIdWithLogicExpire(String cacheKeyPrefix, ID id, Class<R> type,
                                              Function<ID, R> dbFeedback, Long time, TimeUnit unit) {
        String cacheKey = cacheKeyPrefix + id;
        // 查询缓存
        String redisJson = stringRedisTemplate.opsForValue().get(cacheKey);

        // 不存在返回 null
        if (StrUtil.isBlank(redisJson)) {
            return null;
        }

        // 命中
        RedisData redisData = JSONUtil.toBean(redisJson, RedisData.class);
//        log.debug("class:", redisData);
        LocalDateTime expireTime = redisData.getExpireTime();
        Object data = redisData.getData();
        R r = JSONUtil.toBean((JSONObject) data, type);
//        log.debug("class:", shop);
        if (expireTime.isBefore(LocalDateTime.now())) {
            return r;
        }


        String lockKey = LOCK_SHOP_KEY + id;
        boolean tryLock = tryLock(lockKey);
        if (tryLock) {
            CACHE_REBUILD_EXECUTOR.submit(() -> {
                try {
                    R r1 = dbFeedback.apply(id);
                    this.setWithLogicalExpire(cacheKey, r1, time, unit);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    unLock(lockKey);
                }
            });
        }

        return r;
    }


    /**
     * 互斥锁
     * @param key key
     * @return true成功，false失败
     */
    public boolean tryLock(String key) {
        Boolean ifAbsent = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", LOCK_SHOP_TTL, TimeUnit.SECONDS);
        return BooleanUtil.isTrue(ifAbsent);
    }
    // 释放锁
    public void unLock(String key) {
        stringRedisTemplate.delete(key);
    }
}
