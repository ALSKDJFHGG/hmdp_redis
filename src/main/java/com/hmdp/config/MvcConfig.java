package com.hmdp.config;

import com.hmdp.utils.LoginInterception;
import com.hmdp.utils.RefreshTokenInterception;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.annotation.Resource;

@Configuration
public class MvcConfig implements WebMvcConfigurer {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LoginInterception())
                .excludePathPatterns(
                        "/user/code",
                        "/user/login",
                        "/blog/**",
                        "/shop/**",
                        "/voucher/**"
                )
                .order(1);
        registry.addInterceptor(new RefreshTokenInterception(stringRedisTemplate))
                .addPathPatterns("/**")
                .order(0);
    }

}
