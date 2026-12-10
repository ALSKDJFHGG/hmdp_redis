package com.hmdp;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.LOGIN_USER_KEY;

/**
 * 多人秒杀测试类，批量生成tokens
 */
@SpringBootTest
public class MulOrderTests {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    private static final String filePath = "E:\\study\\Java_study\\project\\黑马点评测试\\JMeter\\test.txt";

    @Test
    void generateTokens() {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(filePath, StandardCharsets.UTF_8))) {
            for (int id = 1; id <= 10; id++) {

                String token = UUID.randomUUID().toString();
                String userToken = LOGIN_USER_KEY + token;

                bw.write(token);
                bw.newLine();

                HashMap<String, String> userMap = new HashMap<>();
                userMap.put("id", String.valueOf(id));

                stringRedisTemplate.opsForHash().putAll(userToken, userMap);
                stringRedisTemplate.expire(userToken, 15, TimeUnit.SECONDS);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
