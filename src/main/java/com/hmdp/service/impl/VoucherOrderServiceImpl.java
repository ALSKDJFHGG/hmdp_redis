package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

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
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();

    private IVoucherOrderService proxy;

    @PostConstruct
    private void init() {
        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
    }

    @PreDestroy
    private void shutdown() {
        SECKILL_ORDER_EXECUTOR.shutdown();
        try {
            if (!SECKILL_ORDER_EXECUTOR.awaitTermination(30, TimeUnit.SECONDS)) {
                SECKILL_ORDER_EXECUTOR.shutdownNow();
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private void initConsumerGroup() {
        try {
            stringRedisTemplate.opsForStream().createGroup(VoucherOrderHandler.queueName, VoucherOrderHandler.groupName);
        } catch (Exception e) {
            // 如果组已存在，会报错，忽略即可
            log.info("消费者组 {} 已存在或创建完成", VoucherOrderHandler.groupName);
        }
    }

    private class VoucherOrderHandler implements Runnable {
        final static String queueName = "stream.orders";
        final static String groupName = "g1";
        final static String consumerName = "c1";

        @Override
        public void run() {
            initConsumerGroup();
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    List<MapRecord<String, Object, Object>> read = stringRedisTemplate.opsForStream().read(
                            Consumer.from(groupName, consumerName),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                            StreamOffset.create(queueName, ReadOffset.lastConsumed())
                    );

                    if (read == null || read.isEmpty()) {
                        continue;
                    }

                    processRecord(read);

                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) {
                        log.error("订单消费被中断！");
                        break;
                    }
                    log.error("异常订单处理");
                    handlerPendingList();
                }
            }
        }
    }

    private void handlerPendingList() {
        String failPendingId = null;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                List<MapRecord<String, Object, Object>> read = stringRedisTemplate.opsForStream().read(
                        Consumer.from(VoucherOrderHandler.groupName, VoucherOrderHandler.consumerName),
                        StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                        StreamOffset.create(VoucherOrderHandler.queueName, ReadOffset.from("0"))
                );

                if (read == null || read.isEmpty()) {
                    return;
                }

                failPendingId = read.get(0).getId().toString();

                processRecord(read);

            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    log.error("订单消费被中断！");
                    break;
                }
                log.error("pending 处理失败: {}", failPendingId, e);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void processRecord(List<MapRecord<String, Object, Object>> read) {
        MapRecord<String, Object, Object> mapRecord = read.get(0);
        Map<Object, Object> map = mapRecord.getValue();
        VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(map, new VoucherOrder(), true);

        HandlerVoucherOrder(voucherOrder);

        stringRedisTemplate.opsForStream().acknowledge(VoucherOrderHandler.queueName, VoucherOrderHandler.groupName, mapRecord.getId());
    }

    /*
    private final BlockingQueue<VoucherOrder> orderQueue = new ArrayBlockingQueue<>(512 * 512);
    private class VoucherOrderHandler implements Runnable {
        @Override
        public void run() {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    VoucherOrder voucherOrder = orderQueue.take();
                    HandlerVoucherOrder(voucherOrder);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.error("订单消费被中断！");
                    break;
                } catch (Exception e) {
                    log.error("订单处理异常", e);
                }
            }
        }
    }
    */
    private void HandlerVoucherOrder(VoucherOrder voucherOrder) {
        Result result = proxy.createVoucherOrder(voucherOrder);
        if (!result.getSuccess()) {
            log.error("订单下单失败");
        }
    }

    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        Long orderId = redisIdWorker.nextId("order");
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(), userId.toString(), String.valueOf(orderId)
        );

        proxy = (IVoucherOrderService) AopContext.currentProxy();

        int value = result.intValue();
        if (value != 0) {
            return Result.fail(value == 1 ? "库存不足或不存在" : "重复下单!");
        }

        return Result.ok(orderId);
    }
    /*
    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(), userId.toString()
        );

        int value = result.intValue();
        if (value != 0) {
            return Result.fail(value == 1 ? "库存不足或不存在" : "重复下单!");
        }

        VoucherOrder voucherOrder = new VoucherOrder();

        Long orderId = redisIdWorker.nextId("order");
        voucherOrder.setId(orderId);
        voucherOrder.setUserId(userId);
        voucherOrder.setVoucherId(voucherId);

        orderQueue.add(voucherOrder);

        proxy = (IVoucherOrderService) AopContext.currentProxy();

        return Result.ok(orderId);
    }
    */
    /*
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 1,查询优惠券信息
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        // 2，判断秒杀是否开始,秒杀是否结束
        LocalDateTime beginTime = seckillVoucher.getBeginTime();
        if (LocalDateTime.now().isBefore(beginTime)) {
            return Result.fail("秒杀尚未开始");
        }
        LocalDateTime endTime = seckillVoucher.getEndTime();
        if (LocalDateTime.now().isAfter(endTime)) {
            return Result.fail("秒杀已结束");
        }
        // 3，判断库存
        Integer stock = seckillVoucher.getStock();
        if (stock < 1) {
            return Result.fail("库存不足");
        }

        Long userId = UserHolder.getUser().getId();
        // 获取锁
//        SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        boolean isLock = lock.tryLock();

        if (!isLock) {
            return Result.fail("请勿重复下单");
        }

        try {
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        } finally {
            lock.unlock();
        }
    }
    */
    @Transactional
    public Result createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        Long voucherId = voucherOrder.getVoucherId();
        Integer count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
        if (count > 0) {
            return Result.fail("用户已经购买过");
        }
        // 4，扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId).gt("stock", 0)
                .update();
        if (!success) {
            return Result.fail("库存不足");
        }
        // 5，创建订单
        save(voucherOrder);
        // 6，返回订单id
        return Result.ok(voucherOrder);
    }
}
