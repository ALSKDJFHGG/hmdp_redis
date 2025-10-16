package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSON;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.*;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Slf4j
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Override
    public Result queryById(Long id) {
        // Shop shop = queryByIdWithOptimistic(id);
//        Shop shop = queryByIdWithLock(id);
        Shop shop = queryByIdWithLogicExpire(id);
        if (shop == null) {
            return Result.fail("店铺不存在");
        }
        return Result.ok(shop);
    }


    // 使用互斥锁解决缓存穿透
    public Shop queryByIdWithLock(Long id) {
        String shopJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        if (StrUtil.isNotBlank(shopJson)) {
            return JSONUtil.toBean(shopJson, Shop.class);
        }

        if (shopJson != null) {
            return null;
        }

        String key = LOCK_SHOP_KEY + id.toString();
        Shop shop = null;
        try {
            log.debug("获取锁成功");
            boolean tryLock = tryLock(key);
            if (!tryLock) {
                Thread.sleep(50);
                return queryByIdWithLock(id);
            }
            shop = this.getById(id);
            Thread.sleep(200);
            if (BeanUtil.isEmpty(shop)) {
                stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
                return null;
            }
            stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }finally {
            unLock(key);
        }
        return shop;
    }

    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    // 使用逻辑过期解决缓存击穿
    public Shop queryByIdWithLogicExpire(Long id) {
        // 查询缓存
        String redisJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        // 不存在返回 null
        if (StrUtil.isBlank(redisJson)) {
            return null;
        }

        // 命中
        RedisData redisData = JSONUtil.toBean(redisJson, RedisData.class);
//        log.debug("class:", redisData);
        LocalDateTime expireTime = redisData.getExpireTime();
        Shop shop = JSONUtil.toBean((JSONObject) redisData.getData(), Shop.class);
//        log.debug("class:", shop);
        if (expireTime.isBefore(LocalDateTime.now())) {
            return (Shop) shop;
        }

        String key = CACHE_SHOP_KEY + id.toString();
        boolean tryLock = tryLock(key);
        if (tryLock) {
            CACHE_REBUILD_EXECUTOR.submit(() -> {
                try {
                    Shop shopSQL = this.getById(id);
                    redisData.setData(shopSQL);
                    redisData.setExpireTime(LocalDateTime.now().plusMinutes(CACHE_SHOP_TTL));
                    stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    unLock(key);
                }
            });
        }

        return shop;
    }

    //


    // 缓存重建
    public Shop queryByIdWithOptimistic(Long id) {
        // 查询缓存
        String shopJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        // 存在返回
        if (StrUtil.isNotBlank(shopJson)) {
            return JSONUtil.toBean(shopJson, Shop.class);
        }

        // 不存在返回 null
        if (shopJson != null) {
            return null;
        }

        // 缓存重建
        Shop shop = this.getById(id);
        if (BeanUtil.isEmpty(shop)) {
            stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        // 存在，写入缓存
        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);

        return shop;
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

    @Override
    @Transactional
    public Result update(Shop shop) {
        Long id = shop.getId();
        if (id == null) {
            return Result.fail("店铺id不能为空");
        }
        this.updateById(shop);
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);
        return Result.ok();
    }
}
