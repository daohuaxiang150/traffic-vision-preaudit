package com.zhengshen;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
@EnableResilientMethods
public class ZhengshenApplication {

    public static void main(String[] args) {
        SpringApplication.run(ZhengshenApplication.class, args);
    }
}
