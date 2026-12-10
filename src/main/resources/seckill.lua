-- 优惠券ID
local voucherId = ARGV[1]
-- 用户ID
local userId = ARGV[2]

-- 库存key
local stockKey = 'seckill:stock:' .. voucherId
-- 订单key（保存已经下单的用户集合）
local orderKey = 'seckill:order:' .. voucherId

local stock = tonumber(redis.call('get', stockKey))
if (not stock) or (stock <= 0) then
-- 库存不存在或不足
    return 1
end

-- 判断用户是否已经下单
if redis.call('sismember', orderKey, userId) == 1 then
-- 重复下单
    return 2
end

-- 扣减库存
redis.call('incrby', stockKey, -1)
-- 标记该用户已抢到
redis.call('sadd', orderKey, userId)

-- 成功
return 0
