package com.hmdp.config;

import com.hmdp.utils.UserInterception;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class MvcConfig implements WebMvcConfigurer {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new UserInterception())
                .excludePathPatterns(
                        "/user/code",
                        "/user/login",
                        "/blog/**"
                );
    }
}
